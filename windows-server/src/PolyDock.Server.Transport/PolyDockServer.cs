using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using PolyDock.Server.Modules;
using PolyDock.Server.Protocol;

namespace PolyDock.Server.Transport;

/// <summary>Receives an authenticated datagram. The payload is valid only during the call.</summary>
public delegate void DatagramHandler(Session session, in DatagramHeader header, ReadOnlySpan<byte> payload);

/// <summary>The TLS listener on TCP and the datagram socket on UDP.</summary>
public sealed partial class PolyDockServer : IAsyncDisposable
{
    private readonly ServerOptions _options;
    private readonly ServerIdentity _identity;
    private readonly PairedDeviceStore _devices;
    private readonly PairingCoordinator _pairing;
    private readonly SessionRegistry _sessions;
    private readonly ILog _log;
    private readonly FailureLimiter _limiter = new();
    private readonly PendingConnections _pending;
    private readonly ModuleHost _modules;
    private readonly CancellationTokenSource _stopping = new();
    private readonly ConcurrentDictionary<Task, bool> _connections = new();
    private readonly List<Task> _loops = [];
    private TcpListener? _tcp;
    private Socket? _udp;
    private bool _disposed;

    public PolyDockServer(
        ServerOptions options,
        ServerIdentity identity,
        PairedDeviceStore devices,
        PairingCoordinator pairing,
        SessionRegistry sessions,
        ILog? log = null,
        ModuleHost? modules = null)
    {
        _options = options;
        _identity = identity;
        _devices = devices;
        _pairing = pairing;
        _sessions = sessions;
        _log = log ?? NullLog.Instance;
        _pending = new PendingConnections(options.MaxPendingConnections, options.MaxPendingPerAddress);
        // The caller owns a host it passes in, and disposes it.
        _modules = modules ?? new ModuleHost(_log);
        _devices.KeyRevoked += _sessions.EndForDevice;
    }

    /// <summary>The port actually bound; differs from the option only when that was 0.</summary>
    public int TcpPort { get; private set; }

    public int UdpPort { get; private set; }

    /// <summary>A phone was refused. Raised on a network thread.</summary>
    public event Action<VersionMismatchInfo>? VersionMismatch;

    /// <summary>A phone finished pairing. Raised on a network thread.</summary>
    public event Action<string>? DevicePaired;

    /// <summary>Observes every datagram. Features receive theirs through the module host.</summary>
    public event DatagramHandler? DatagramReceived;

    /// <summary>
    /// Takes over an authenticated BULK connection. Until a feature sets it, the
    /// connection is held open and closed if the phone sends anything.
    /// </summary>
    public Func<Session, Stream, CancellationToken, Task>? BulkHandler { get; set; }

    /// <exception cref="SocketException">A port is already in use.</exception>
    public void Start()
    {
        // A PC with IPv6 switched off still has to be reachable over IPv4.
        var bindAddress = _options.BindAddress.Equals(IPAddress.IPv6Any) && !Socket.OSSupportsIPv6
            ? IPAddress.Any
            : _options.BindAddress;
        var dualMode = bindAddress.Equals(IPAddress.IPv6Any);

        _tcp = new TcpListener(bindAddress, _options.TcpPort);
        if (dualMode) _tcp.Server.DualMode = true;
        _tcp.Start();
        TcpPort = ((IPEndPoint)_tcp.LocalEndpoint).Port;

        _udp = new Socket(bindAddress.AddressFamily, SocketType.Dgram, ProtocolType.Udp);
        if (dualMode) _udp.DualMode = true;
        if (OperatingSystem.IsWindows())
        {
            // Without this, an ICMP "port unreachable" makes the next receive throw.
            const int SioUdpConnectionReset = unchecked((int)0x9800000C);
            _udp.IOControl(SioUdpConnectionReset, [0, 0, 0, 0], null);
        }

        _udp.Bind(new IPEndPoint(bindAddress, _options.UdpPort));
        UdpPort = ((IPEndPoint)_udp.LocalEndPoint!).Port;

        _loops.Add(Task.Run(AcceptLoopAsync));
        _loops.Add(Task.Run(ReceiveLoopAsync));
        _loops.Add(Task.Run(KeepaliveLoopAsync));
        _log.Info($"Listening on TCP {TcpPort} and UDP {UdpPort}.");
    }

    private async Task AcceptLoopAsync()
    {
        while (!_stopping.IsCancellationRequested)
        {
            Socket socket;
            try
            {
                socket = await _tcp!.AcceptSocketAsync(_stopping.Token);
            }
            catch (OperationCanceledException)
            {
                return;
            }
            catch (ObjectDisposedException)
            {
                return;
            }
            catch (SocketException exception)
            {
                _log.Warn($"Accept failed: {exception.SocketErrorCode}.");
                await Task.Delay(200);
                continue;
            }

            var connection = Task.Run(() => HandleConnectionAsync(socket));
            _connections.TryAdd(connection, true);
            _ = connection.ContinueWith(
                done => _connections.TryRemove(done, out _),
                CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
        }
    }

    private async Task ReceiveLoopAsync()
    {
        // Larger than a legal datagram, so an oversized one is seen and discarded.
        var buffer = new byte[2048];
        var plaintext = new byte[DatagramHeader.MaxDatagramSize];
        var from = new SocketAddress(_udp!.AddressFamily);

        while (!_stopping.IsCancellationRequested)
        {
            int length;
            try
            {
                length = await _udp.ReceiveFromAsync(buffer.AsMemory(), SocketFlags.None, from, _stopping.Token);
            }
            catch (OperationCanceledException)
            {
                return;
            }
            catch (ObjectDisposedException)
            {
                return;
            }
            catch (SocketException)
            {
                continue;
            }

            Receive(buffer.AsSpan(0, length), plaintext, from);
        }
    }

    /// <summary>Unauthenticated datagrams are dropped without a reply.</summary>
    private void Receive(ReadOnlySpan<byte> datagram, byte[] plaintext, SocketAddress from)
    {
        if (datagram.Length is < DatagramHeader.Size + DatagramHeader.TagSize or > DatagramHeader.MaxDatagramSize) return;
        var sessionId = BinaryPrimitives.ReadUInt32BigEndian(datagram[8..]);
        if (!_sessions.TryGet(sessionId, out var session)) return;
        if (!session!.TryOpen(datagram, plaintext, out var header)) return;

        if (session.UdpRoute is not UdpRoute route || !route.Matches(from))
        {
            // TCP refuses public addresses, so a datagram cannot move a session to one.
            if (!IsLocalSource(from)) return;
            session.SetUdpRoute(UdpRoute.To(_udp!, from));
        }

        Dispatch(session, header, plaintext);
    }

    private void Dispatch(Session session, in DatagramHeader header, byte[] plaintext)
    {
        if (header.StreamType == StreamType.Keepalive) return;
        try
        {
            _modules.DispatchDatagram(session, header, plaintext.AsSpan(0, header.PayloadLength));
            DatagramReceived?.Invoke(session, header, plaintext.AsSpan(0, header.PayloadLength));
        }
        catch (Exception exception)
        {
            _log.Warn($"Datagram handler failed: {exception.GetType().Name}.");
        }
    }

    // Only runs when a session's address changes, so the allocation does not matter.
    private static bool IsLocalSource(SocketAddress from)
    {
        var any = from.Family == AddressFamily.InterNetworkV6 ? IPAddress.IPv6Any : IPAddress.Any;
        var address = ((IPEndPoint)new IPEndPoint(any, 0).Create(from)).Address;
        return LocalAddresses.IsLocal(address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address);
    }

    private async Task KeepaliveLoopAsync()
    {
        var scratch = new byte[DatagramHeader.MaxDatagramSize];
        using var timer = new PeriodicTimer(_options.KeepaliveInterval);
        try
        {
            while (await timer.WaitForNextTickAsync(_stopping.Token))
            {
                foreach (var session in _sessions.Snapshot())
                {
                    try
                    {
                        // A stuck tunnel must not hold up the other phones.
                        using var limit = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token, session.Ended);
                        limit.CancelAfter(_options.KeepaliveInterval);
                        await session.SendDatagramAsync(
                            StreamType.Keepalive, 0, DatagramFlags.None, [], scratch, limit.Token);
                    }
                    catch (OperationCanceledException) when (!_stopping.IsCancellationRequested)
                    {
                    }
                    catch (Exception exception) when (exception is not OperationCanceledException)
                    {
                        // One broken connection must not stop keepalives for every phone.
                        _log.Warn($"Keepalive failed: {exception.GetType().Name}.");
                    }
                }
            }
        }
        catch (OperationCanceledException)
        {
        }
    }

    public async ValueTask DisposeAsync()
    {
        if (_disposed) return;
        _disposed = true;
        _devices.KeyRevoked -= _sessions.EndForDevice;

        await _stopping.CancelAsync();
        _sessions.EndAll();
        _tcp?.Stop();
        _udp?.Dispose();

        try
        {
            await Task.WhenAll([.. _loops, .. _connections.Keys]).WaitAsync(TimeSpan.FromSeconds(3));
        }
        catch (Exception exception) when (exception is TimeoutException or OperationCanceledException)
        {
            _log.Warn("Some connections did not stop in time.");
        }
    }
}
