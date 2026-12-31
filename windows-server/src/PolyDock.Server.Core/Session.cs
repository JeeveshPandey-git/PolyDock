using System.Diagnostics;
using PolyDock.Server.Modules;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server;

/// <summary>Somewhere to send sealed datagrams: a UDP address or a USB tunnel.</summary>
public interface IDatagramRoute
{
    /// <summary>Drops the datagram rather than queueing it behind a slow one.</summary>
    ValueTask SendAsync(ReadOnlyMemory<byte> datagram, CancellationToken cancellationToken);
}

/// <summary>
/// Everything that lives exactly as long as one CONTROL connection, including the
/// datagram keys and sequence numbers. Thread safe.
/// </summary>
public sealed class Session : IModuleSession, IDisposable
{
    private readonly CancellationTokenSource _ended = new();
    private readonly SemaphoreSlim _controlWriting = new(1, 1);
    private Stream? _control;
    private CancellationToken _controlToken;
    private readonly DatagramOpener _opener;
    private readonly DatagramSealer _sealer;
    private readonly Lock _openLock = new();
    private readonly Lock _sealLock = new();
    private IDatagramRoute? _udp;
    private IDatagramRoute? _realtimeTunnel;
    private IDatagramRoute? _videoTunnel;
    private bool _disposed;

    public Session(
        uint id,
        string deviceId,
        string deviceName,
        string phoneVersionName,
        bool viaUsb,
        byte[] udpSecret,
        byte protocolVersion,
        TimeProvider? time = null)
    {
        Id = id;
        DeviceId = deviceId;
        DeviceName = deviceName;
        PhoneVersionName = phoneVersionName;
        ViaUsb = viaUsb;
        ConnectedAt = (time ?? TimeProvider.System).GetUtcNow();
        Ended = _ended.Token;

        var keys = DatagramKeys.Derive(udpSecret, id);
        _opener = new DatagramOpener(keys.ClientToServer, protocolVersion, id);
        _sealer = new DatagramSealer(keys.ServerToClient, protocolVersion, id);
    }

    public uint Id { get; }

    public string DeviceId { get; }

    public string DeviceName { get; }

    public string PhoneVersionName { get; }

    public bool ViaUsb { get; }

    public DateTimeOffset ConnectedAt { get; }

    /// <summary>Cancelled when the session is over.</summary>
    public CancellationToken Ended { get; }

    /// <summary>
    /// Makes <see cref="SendAsync"/> write to this stream. Writes are cancelled by
    /// <paramref name="writeToken"/>, which belongs to the connection: a caller's own
    /// token must never cut a frame in half.
    /// </summary>
    public void AttachControl(Stream stream, CancellationToken writeToken)
    {
        _controlToken = writeToken;
        Volatile.Write(ref _control, stream);
    }

    public void DetachControl() => Volatile.Write(ref _control, null);

    /// <summary>One writer at a time: modules and the ping reply share the stream.</summary>
    public async ValueTask SendAsync(Envelope message, CancellationToken cancellationToken = default)
    {
        await _controlWriting.WaitAsync(cancellationToken);
        try
        {
            if (Volatile.Read(ref _control) is { } stream)
            {
                await ControlFraming.WriteAsync(stream, message, _controlToken);
            }
        }
        catch (Exception exception) when (exception is IOException or ObjectDisposedException or OperationCanceledException)
        {
            End();
        }
        finally
        {
            _controlWriting.Release();
        }
    }

    public IDatagramRoute? UdpRoute => Volatile.Read(ref _udp);

    public void SetUdpRoute(IDatagramRoute route) => Volatile.Write(ref _udp, route);

    public void SetTunnel(bool video, IDatagramRoute route) =>
        Volatile.Write(ref video ? ref _videoTunnel : ref _realtimeTunnel, route);

    /// <summary>Removes a tunnel, unless a newer connection already replaced it.</summary>
    public void ClearTunnel(bool video, IDatagramRoute route) =>
        Interlocked.CompareExchange(ref video ? ref _videoTunnel : ref _realtimeTunnel, null, route);

    public IDatagramRoute? RouteFor(StreamType streamType)
    {
        var video = streamType is StreamType.WebcamVideo or StreamType.DisplayVideo;
        return Volatile.Read(ref video ? ref _videoTunnel : ref _realtimeTunnel) ?? UdpRoute;
    }

    public bool TryOpen(ReadOnlySpan<byte> datagram, Span<byte> plaintext, out DatagramHeader header)
    {
        lock (_openLock)
        {
            if (!_disposed) return _opener.TryOpen(datagram, plaintext, out header);
        }

        header = default;
        return false;
    }

    /// <summary>Seals into <paramref name="scratch"/> and sends on whichever route suits the stream.</summary>
    public ValueTask SendDatagramAsync(
        StreamType streamType,
        byte streamId,
        DatagramFlags flags,
        ReadOnlySpan<byte> payload,
        Memory<byte> scratch,
        CancellationToken cancellationToken = default)
    {
        var route = RouteFor(streamType);
        if (route is null) return ValueTask.CompletedTask;

        int length;
        lock (_sealLock)
        {
            if (_disposed) return ValueTask.CompletedTask;
            var micros = (ulong)(Stopwatch.GetTimestamp() * (1_000_000.0 / Stopwatch.Frequency));
            length = _sealer.Seal(streamType, streamId, flags, micros, payload, scratch.Span);
        }

        return route.SendAsync(scratch[..length], cancellationToken);
    }

    public void End()
    {
        try
        {
            _ended.Cancel();
        }
        catch (ObjectDisposedException)
        {
        }
    }

    public void Dispose()
    {
        End();
        lock (_openLock)
        lock (_sealLock)
        {
            if (_disposed) return;
            _disposed = true;
            _opener.Dispose();
            _sealer.Dispose();
        }
    }
}
