using System.Buffers;
using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using Google.Protobuf;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Transport;

// The TCP side: TLS, then Hello, then either pairing or session authentication.
public sealed partial class PolyDockServer
{
    /// <summary>Nothing sent before authentication is larger than a J-PAKE round.</summary>
    private const int MaxUnauthenticatedMessage = 16 * 1024;

    private static readonly TimeSpan CloseGrace = TimeSpan.FromSeconds(2);

    /// <summary>One connection until it has authenticated.</summary>
    private sealed class Connection(
        Socket socket, SslStream stream, IPAddress remote, CancellationTokenSource deadline, PendingConnections pending)
    {
        private int _released;

        public Socket Socket { get; } = socket;

        public SslStream Stream { get; } = stream;

        public IPAddress Remote { get; } = remote;

        public CancellationTokenSource Deadline { get; } = deadline;

        /// <summary>Stops counting this connection against the unauthenticated limit.</summary>
        public void ReleasePending()
        {
            if (Interlocked.Exchange(ref _released, 1) == 0) pending.Release(Remote);
        }

        public ValueTask SendAsync(Envelope message, CancellationToken cancellationToken) =>
            ControlFraming.WriteAsync(Stream, message, cancellationToken);

        public ValueTask<Envelope?> ReadAsync() =>
            ControlFraming.ReadAsync(Stream, MaxUnauthenticatedMessage, Deadline.Token);
    }

    private async Task HandleConnectionAsync(Socket socket)
    {
        using var _ = socket;
        if (socket.RemoteEndPoint is not IPEndPoint endPoint) return;

        var remote = endPoint.Address.IsIPv4MappedToIPv6 ? endPoint.Address.MapToIPv4() : endPoint.Address;
        if (!LocalAddresses.IsLocal(remote) || _limiter.IsBlocked(remote.ToString())) return;
        if (!_pending.TryAcquire(remote)) return;

        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token);
        deadline.CancelAfter(_options.HandshakeTimeout);
        Connection? connection = null;
        try
        {
            socket.NoDelay = true;
            await using var network = new NetworkStream(socket, ownsSocket: false);
            await using var tls = new SslStream(network, leaveInnerStreamOpen: false);
            connection = new Connection(socket, tls, remote, deadline, _pending);

            await tls.AuthenticateAsServerAsync(
                new SslServerAuthenticationOptions
                {
                    ServerCertificate = _identity.Certificate,
                    EnabledSslProtocols = SslProtocols.Tls12 | SslProtocols.Tls13,
                    ClientCertificateRequired = false,
                },
                deadline.Token);

            await HandshakeAsync(connection);
        }
        catch (Exception exception) when (exception is IOException or AuthenticationException
            or OperationCanceledException or SocketException or ObjectDisposedException)
        {
            // Disconnects and timeouts are ordinary.
        }
        catch (Exception exception)
        {
            _log.Warn($"Connection from {remote} failed: {exception.GetType().Name}: {exception.Message}");
        }
        finally
        {
            if (connection is null) _pending.Release(remote);
            else connection.ReleasePending();
        }
    }

    private async Task HandshakeAsync(Connection connection)
    {
        var first = await connection.ReadAsync();
        if (first?.BodyCase != Envelope.BodyOneofCase.Hello) return;
        var hello = first.Hello;

        // Checked before anything else, so a mismatched build is told what to update.
        if (hello.ProtocolVersion != _options.ProtocolVersion)
        {
            await RefuseVersionAsync(connection, first.RequestId, hello);
            return;
        }

        if (hello.ClientNonce.Length != SessionAuth.NonceSize || !PeerText.IsValidDeviceId(hello.DeviceId)) return;

        switch (hello.Role)
        {
            case ConnectionRole.Pairing:
                await PairAsync(connection, hello);
                break;
            case ConnectionRole.Control:
            case ConnectionRole.Bulk:
            case ConnectionRole.TunnelRealtime:
            case ConnectionRole.TunnelVideo:
                await AuthenticateAsync(connection, hello);
                break;
        }
    }

    private async Task RefuseVersionAsync(Connection connection, uint requestId, Hello hello)
    {
        var info = new VersionMismatchInfo(
            PeerText.Clean(hello.VersionName, "an unknown version"),
            hello.ProtocolVersion,
            _options.VersionName,
            _options.ProtocolVersion);
        // Anyone on the network can send this, so it counts towards the rate limit.
        _limiter.RecordFailure(connection.Remote.ToString());
        _log.Warn($"Refused {connection.Remote}: phone protocol {info.PhoneProtocolVersion}, PC protocol {info.PcProtocolVersion}.");

        await connection.SendAsync(
            new Envelope
            {
                RequestId = requestId,
                VersionMismatch = new Protocol.V1.VersionMismatch
                {
                    ServerProtocolVersion = _options.ProtocolVersion,
                    ServerVersionName = _options.VersionName,
                    ClientProtocolVersion = hello.ProtocolVersion,
                    ClientVersionName = info.PhoneVersionName,
                },
            },
            connection.Deadline.Token);
        VersionMismatch?.Invoke(info);
        await CloseGracefullyAsync(connection);
    }

    // ---- Pairing (PROTOCOL.md section 3) ----

    private async Task PairAsync(Connection connection, Hello hello)
    {
        var offer = _pairing.Current;
        if (offer is null)
        {
            await RefuseAsync(connection, ErrorCode.PairingClosed, "Open the pairing screen on your PC.");
            return;
        }

        // The user may still be typing the PIN, so the connection lives as long as the code.
        var remaining = offer.ExpiresAt - DateTimeOffset.UtcNow;
        connection.Deadline.CancelAfter(remaining > TimeSpan.Zero && remaining <= PairingCoordinator.Lifetime
            ? remaining
            : PairingCoordinator.Lifetime);

        var serverNonce = RandomNumberGenerator.GetBytes(SessionAuth.NonceSize);
        await SendPairingAsync(connection, new PairingMessage
        {
            Challenge = new PairingChallenge { ServerNonce = ByteString.CopyFrom(serverNonce) },
        });

        var message = await ReadPairingAsync(connection);
        var proven = message?.StepCase switch
        {
            PairingMessage.StepOneofCase.QrProof => CryptographicOperations.FixedTimeEquals(
                message.QrProof.Mac.Span,
                PairingCrypto.QrProof(
                    offer.QrSecret, hello.DeviceId, hello.ClientNonce.Span, serverNonce, _identity.Fingerprint)),
            PairingMessage.StepOneofCase.JpakeRound1 =>
                await RunPinExchangeAsync(connection, hello, offer, serverNonce, message.JpakeRound1),
            _ => false,
        };

        if (!proven)
        {
            _limiter.RecordFailure(connection.Remote.ToString());
            _log.Warn($"Pairing attempt from {connection.Remote} failed.");
            await RefuseAsync(connection, ErrorCode.PairingFailed, "The code did not match.");
            return;
        }

        if (!_pairing.TryComplete(offer))
        {
            await RefuseAsync(connection, ErrorCode.PairingClosed, "The code expired. Start pairing again.");
            return;
        }

        var key = RandomNumberGenerator.GetBytes(SessionAuth.KeySize);
        var name = PeerText.Clean(hello.DeviceName, "Android phone");
        _devices.Add(hello.DeviceId, name, key);
        _log.Info($"Paired a phone from {connection.Remote}.");

        await SendPairingAsync(connection, new PairingMessage
        {
            Complete = new PairingComplete { PairingKey = ByteString.CopyFrom(key), ServerId = _identity.ServerId },
        });
        CryptographicOperations.ZeroMemory(key);
        DevicePaired?.Invoke(name);
        await CloseGracefullyAsync(connection);
    }

    private async Task<bool> RunPinExchangeAsync(
        Connection connection, Hello hello, PairingOffer offer, byte[] serverNonce, JPakeRound1 phoneRound1)
    {
        if (!_pairing.TryReservePinAttempt(offer)) return false;
        try
        {
            var exchange = new JPakeExchange(isPhone: false, hello.DeviceId, _identity.ServerId, offer.Pin);
            var round1 = exchange.CreateRound1();
            exchange.ReceiveRound1(phoneRound1);
            await SendPairingAsync(connection, new PairingMessage { JpakeRound1 = round1 });

            var message = await ReadPairingAsync(connection);
            if (message?.StepCase != PairingMessage.StepOneofCase.JpakeRound2) return false;
            var round2 = exchange.CreateRound2();
            exchange.ReceiveRound2(message.JpakeRound2);
            await SendPairingAsync(connection, new PairingMessage { JpakeRound2 = round2 });

            message = await ReadPairingAsync(connection);
            if (message?.StepCase != PairingMessage.StepOneofCase.JpakeConfirm) return false;

            // The phone proves itself first, so a wrong guess learns nothing about the PIN.
            if (!exchange.VerifyConfirm(message.JpakeConfirm, hello.ClientNonce.Span, serverNonce, _identity.Fingerprint))
            {
                return false;
            }

            await SendPairingAsync(connection, new PairingMessage
            {
                JpakeConfirm = exchange.CreateConfirm(hello.ClientNonce.Span, serverNonce, _identity.Fingerprint),
            });
            return true;
        }
        catch (CryptographicException)
        {
            return false;
        }
    }

    private static async Task<PairingMessage?> ReadPairingAsync(Connection connection)
    {
        var envelope = await connection.ReadAsync();
        return envelope?.BodyCase == Envelope.BodyOneofCase.Pairing ? envelope.Pairing : null;
    }

    private static ValueTask SendPairingAsync(Connection connection, PairingMessage message) =>
        connection.SendAsync(new Envelope { Pairing = message }, connection.Deadline.Token);

    private static async Task RefuseAsync(Connection connection, ErrorCode code, string text)
    {
        await connection.SendAsync(
            new Envelope { Error = new Error { Code = code, Message = text } }, connection.Deadline.Token);
        await CloseGracefullyAsync(connection);
    }

    /// <summary>
    /// Closing with unread input makes Windows reset the connection, which can discard
    /// the message just sent. So finish our side, then wait briefly for the phone.
    /// </summary>
    private static async Task CloseGracefullyAsync(Connection connection)
    {
        await connection.Stream.ShutdownAsync();
        connection.Socket.Shutdown(SocketShutdown.Send);
        using var limit = new CancellationTokenSource(CloseGrace);
        var sink = new byte[512];
        for (var total = 0; total < MaxUnauthenticatedMessage;)
        {
            var read = await connection.Stream.ReadAsync(sink, limit.Token);
            if (read == 0) return;
            total += read;
        }
    }

    // ---- Session authentication (PROTOCOL.md section 4) ----

    private async Task AuthenticateAsync(Connection connection, Hello hello)
    {
        // An unknown device is taken through the same steps, so it learns nothing.
        var known = _devices.TryGetKey(hello.DeviceId, out var key);
        if (!known) key = RandomNumberGenerator.GetBytes(SessionAuth.KeySize);

        var serverNonce = RandomNumberGenerator.GetBytes(SessionAuth.NonceSize);
        await connection.SendAsync(
            new Envelope
            {
                Challenge = new Challenge
                {
                    ServerNonce = ByteString.CopyFrom(serverNonce),
                    ProtocolVersion = _options.ProtocolVersion,
                    VersionName = _options.VersionName,
                    Codename = _options.Codename,
                },
            },
            connection.Deadline.Token);

        var reply = await connection.ReadAsync();
        if (reply?.BodyCase != Envelope.BodyOneofCase.Auth) return;

        var transcript = SessionAuth.Transcript(
            hello.Role, hello.DeviceId, hello.ClientNonce.Span, serverNonce,
            hello.ProtocolVersion, _options.ProtocolVersion, _identity.Fingerprint);
        var valid = CryptographicOperations.FixedTimeEquals(
            reply.Auth.Mac.Span, SessionAuth.ClientMac(key, transcript));
        if (!valid || !known)
        {
            _limiter.RecordFailure(connection.Remote.ToString());
            _log.Warn($"Authentication failed for {connection.Remote}.");
            return; // No reply.
        }

        var serverMac = ByteString.CopyFrom(SessionAuth.ServerMac(key, transcript));
        if (hello.Role == ConnectionRole.Control)
        {
            await RunControlAsync(connection, hello, key, serverMac);
            return;
        }

        if (!_sessions.TryGet(hello.SessionId, out var session) || session!.DeviceId != hello.DeviceId) return;

        using var linked = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token, session.Ended);
        await connection.SendAsync(
            new Envelope { AuthOk = new AuthOk { Mac = serverMac, SessionId = session.Id } },
            connection.Deadline.Token);
        connection.ReleasePending();

        if (hello.Role == ConnectionRole.Bulk) await RunBulkAsync(connection, session, linked.Token);
        else await RunTunnelAsync(connection, session, hello.Role == ConnectionRole.TunnelVideo, linked.Token);
    }

    private async Task RunControlAsync(Connection connection, Hello hello, byte[] pairingKey, ByteString serverMac)
    {
        var udpSecret = RandomNumberGenerator.GetBytes(DatagramKeys.SecretSize);
        var session = new Session(
            _sessions.NewId(),
            hello.DeviceId,
            _devices.List().FirstOrDefault(d => d.DeviceId == hello.DeviceId)?.Name ?? "Android phone",
            PeerText.Clean(hello.VersionName, "unknown"),
            IPAddress.IsLoopback(connection.Remote), // adb reverse arrives on loopback
            udpSecret,
            _options.ProtocolVersion);
        try
        {
            // Registered before AuthOk, so BULK and tunnels can attach immediately.
            _sessions.Add(session);

            // The phone may have been removed while it was authenticating.
            if (!_devices.TryGetKey(hello.DeviceId, out var current)
                || !CryptographicOperations.FixedTimeEquals(current, pairingKey))
            {
                return;
            }

            await connection.SendAsync(
                new Envelope
                {
                    AuthOk = new AuthOk
                    {
                        Mac = serverMac,
                        SessionId = session.Id,
                        UdpSecret = ByteString.CopyFrom(udpSecret),
                    },
                },
                connection.Deadline.Token);
            connection.ReleasePending();
            _devices.Touch(hello.DeviceId);
            _log.Info($"Session started from {connection.Remote}.");

            await ControlLoopAsync(connection.Stream, session);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(udpSecret);
            _sessions.Remove(session);
        }
    }

    private async Task ControlLoopAsync(Stream stream, Session session)
    {
        using var alive = CancellationTokenSource.CreateLinkedTokenSource(_stopping.Token, session.Ended);
        alive.CancelAfter(_options.PingTimeout);
        session.AttachControl(stream, alive.Token);
        try
        {
            await _modules.OpenAsync(session, alive.Token);
            while (await ControlFraming.ReadAsync(stream, ControlFraming.MaxMessageSize, alive.Token) is { } message)
            {
                switch (message.BodyCase)
                {
                    case Envelope.BodyOneofCase.Ping:
                        var received = MonotonicMicros();
                        alive.CancelAfter(_options.PingTimeout);
                        await session.SendAsync(
                            new Envelope
                            {
                                RequestId = message.RequestId,
                                Pong = new Pong
                                {
                                    PingSentAtUs = message.Ping.SentAtUs,
                                    ReceivedAtUs = received,
                                    SentAtUs = MonotonicMicros(),
                                },
                            },
                            alive.Token);
                        break;

                    default:
                        if (await _modules.DispatchControlAsync(session, message, alive.Token)) break;
                        // Never answer an Error with an Error, or the two sides could loop.
                        if (message.RequestId == 0 || message.BodyCase == Envelope.BodyOneofCase.Error) break;
                        await session.SendAsync(
                            new Envelope
                            {
                                RequestId = message.RequestId,
                                Error = new Error { Code = ErrorCode.Unsupported, Message = "Not supported." },
                            },
                            alive.Token);
                        break;
                }
            }
        }
        finally
        {
            session.DetachControl();
            await _modules.CloseAsync(session);
        }
    }

    private async Task RunBulkAsync(Connection connection, Session session, CancellationToken ended)
    {
        if (BulkHandler is { } handler)
        {
            await handler(session, connection.Stream, ended);
            return;
        }

        if (await _modules.HandleBulkAsync(session, connection.Stream, ended)) return;

        var one = new byte[1];
        await connection.Stream.ReadAtLeastAsync(one, 1, throwOnEndOfStream: false, ended);
    }

    private async Task RunTunnelAsync(
        Connection connection, Session session, bool video, CancellationToken ended)
    {
        var route = new TunnelRoute(connection.Stream);
        var buffer = ArrayPool<byte>.Shared.Rent(DatagramHeader.MaxDatagramSize);
        var plaintext = new byte[DatagramHeader.MaxDatagramSize];
        session.SetTunnel(video, route);
        try
        {
            while (true)
            {
                var length = await TunnelFraming.ReadAsync(connection.Stream, buffer, ended);
                if (length == 0) return;
                if (session.TryOpen(buffer.AsSpan(0, length), plaintext, out var header))
                {
                    Dispatch(session, header, plaintext);
                }
            }
        }
        catch (InvalidDataException)
        {
            _log.Warn("Closed a USB tunnel after a bad frame.");
        }
        finally
        {
            session.ClearTunnel(video, route);
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }

    private static ulong MonotonicMicros() =>
        (ulong)(System.Diagnostics.Stopwatch.GetTimestamp() * (1_000_000.0 / System.Diagnostics.Stopwatch.Frequency));
}
