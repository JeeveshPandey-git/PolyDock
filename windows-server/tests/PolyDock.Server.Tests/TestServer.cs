using System.Net;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Cryptography;
using Google.Protobuf;
using PolyDock.Server.Modules;
using PolyDock.Server.Protocol.V1;
using PolyDock.Server.Transport;

namespace PolyDock.Server.Tests;

/// <summary>A real server on loopback with free ports and a throwaway data folder.</summary>
internal sealed class TestServer : IAsyncDisposable
{
    private readonly TempFolder _folder = new();

    private TestServer(TimeSpan? pingTimeout, TimeSpan? handshakeTimeout, ModuleHost? modules)
    {
        var protector = new TestProtector();
        Identity = ServerIdentity.LoadOrCreate(_folder.Path, protector);
        Devices = new PairedDeviceStore(_folder.Path, protector);
        var options = new ServerOptions
        {
            // Loopback only, so running the tests never asks for a firewall rule.
            BindAddress = IPAddress.Loopback,
            TcpPort = 0,
            UdpPort = 0,
        };
        if (pingTimeout is { } ping) options = options with { PingTimeout = ping };
        if (handshakeTimeout is { } handshake) options = options with { HandshakeTimeout = handshake };
        Server = new PolyDockServer(options, Identity, Devices, Pairing, Sessions, modules: modules);
        Server.Start();
    }

    public ServerIdentity Identity { get; }

    public PairedDeviceStore Devices { get; }

    public PairingCoordinator Pairing { get; } = new();

    public SessionRegistry Sessions { get; } = new();

    public PolyDockServer Server { get; }

    public static TestServer Start(
        TimeSpan? pingTimeout = null, TimeSpan? handshakeTimeout = null, ModuleHost? modules = null) =>
        new(pingTimeout, handshakeTimeout, modules);

    /// <summary>Registers a phone without going through pairing.</summary>
    public byte[] Trust(string deviceId)
    {
        var key = RandomNumberGenerator.GetBytes(32);
        Devices.Add(deviceId, "Test phone", key);
        return key;
    }

    public async ValueTask DisposeAsync()
    {
        await Server.DisposeAsync();
        Identity.Dispose();
        _folder.Dispose();
    }
}

/// <summary>The phone's side of the protocol, as the Android app will implement it.</summary>
internal sealed class TestPhone : IAsyncDisposable
{
    private readonly TcpClient _tcp;

    private TestPhone(TcpClient tcp, SslStream stream)
    {
        _tcp = tcp;
        Stream = stream;
    }

    public SslStream Stream { get; }

    public byte[] ClientNonce { get; } = RandomNumberGenerator.GetBytes(32);

    public static async Task<TestPhone> ConnectAsync(TestServer server, CancellationToken token)
    {
        var tcp = new TcpClient();
        await tcp.ConnectAsync(IPAddress.Loopback, server.Server.TcpPort, token);
        var pinned = server.Identity.Fingerprint;
        var stream = new SslStream(tcp.GetStream(), false, (_, certificate, _, _) =>
            certificate is not null && SHA256.HashData(certificate.GetRawCertData()).AsSpan().SequenceEqual(pinned));
        await stream.AuthenticateAsClientAsync(new SslClientAuthenticationOptions { TargetHost = "PolyDock" }, token);
        return new TestPhone(tcp, stream);
    }

    public ValueTask SendAsync(Envelope message, CancellationToken token) =>
        ControlFraming.WriteAsync(Stream, message, token);

    public ValueTask<Envelope?> ReadAsync(CancellationToken token) =>
        ControlFraming.ReadAsync(Stream, cancellationToken: token);

    public ValueTask HelloAsync(
        ConnectionRole role, string deviceId, CancellationToken token, uint? protocolVersion = null, uint sessionId = 0) =>
        SendAsync(
            new Envelope
            {
                Hello = new Hello
                {
                    Role = role,
                    DeviceId = deviceId,
                    DeviceName = "Test phone",
                    ClientNonce = ByteString.CopyFrom(ClientNonce),
                    ProtocolVersion = protocolVersion ?? AppVersion.ProtocolVersion,
                    VersionName = "9.9.9-test",
                    Codename = "Test",
                    SessionId = sessionId,
                },
            },
            token);

    /// <summary>Hello, Challenge, Auth. Returns null if the PC closed instead of answering.</summary>
    public async Task<AuthOk?> AuthenticateAsync(
        TestServer server, ConnectionRole role, string deviceId, byte[] key, CancellationToken token, uint sessionId = 0)
    {
        await HelloAsync(role, deviceId, token, sessionId: sessionId);
        var challenge = (await ReadAsync(token))!.Challenge;
        var transcript = SessionAuth.Transcript(
            role, deviceId, ClientNonce, challenge.ServerNonce.Span,
            AppVersion.ProtocolVersion, challenge.ProtocolVersion, server.Identity.Fingerprint);
        await SendAsync(
            new Envelope { Auth = new Auth { Mac = ByteString.CopyFrom(SessionAuth.ClientMac(key, transcript)) } }, token);

        var reply = await ReadOrClosedAsync(token);
        if (reply is null) return null;
        Assert.Equal(SessionAuth.ServerMac(key, transcript), reply.AuthOk.Mac.ToByteArray());
        return reply.AuthOk;
    }

    /// <summary>Null when the connection is closed, whether politely or by a reset.</summary>
    public async Task<Envelope?> ReadOrClosedAsync(CancellationToken token)
    {
        try
        {
            return await ReadAsync(token);
        }
        catch (IOException)
        {
            return null;
        }
    }

    private async Task<PairingMessage> ReadPairingAsync(CancellationToken token)
    {
        var message = await ReadAsync(token);
        Assert.Equal(Envelope.BodyOneofCase.Pairing, message!.BodyCase);
        return message.Pairing;
    }

    private ValueTask SendPairingAsync(PairingMessage message, CancellationToken token) =>
        SendAsync(new Envelope { Pairing = message }, token);

    public async Task<byte[]> ReadServerNonceAsync(string deviceId, CancellationToken token)
    {
        await HelloAsync(ConnectionRole.Pairing, deviceId, token);
        return (await ReadPairingAsync(token)).Challenge.ServerNonce.ToByteArray();
    }

    public async Task<Envelope> PairWithQrAsync(
        TestServer server, string deviceId, byte[] secret, CancellationToken token)
    {
        var serverNonce = await ReadServerNonceAsync(deviceId, token);
        var mac = PairingCrypto.QrProof(secret, deviceId, ClientNonce, serverNonce, server.Identity.Fingerprint);
        await SendPairingAsync(new PairingMessage { QrProof = new QrProof { Mac = ByteString.CopyFrom(mac) } }, token);
        return (await ReadAsync(token))!;
    }

    /// <summary>Returns the pairing key, or null when the PC rejects the PIN.</summary>
    public async Task<byte[]?> PairWithPinAsync(
        TestServer server, string deviceId, string pin, CancellationToken token)
    {
        var serverNonce = await ReadServerNonceAsync(deviceId, token);
        var exchange = new JPakeExchange(isPhone: true, deviceId, server.Identity.ServerId, pin);

        await SendPairingAsync(new PairingMessage { JpakeRound1 = exchange.CreateRound1() }, token);
        var reply = (await ReadAsync(token))!;
        if (reply.BodyCase == Envelope.BodyOneofCase.Error) return null;
        exchange.ReceiveRound1(reply.Pairing.JpakeRound1);

        await SendPairingAsync(new PairingMessage { JpakeRound2 = exchange.CreateRound2() }, token);
        exchange.ReceiveRound2((await ReadPairingAsync(token)).JpakeRound2);

        var fingerprint = server.Identity.Fingerprint;
        await SendPairingAsync(
            new PairingMessage { JpakeConfirm = exchange.CreateConfirm(ClientNonce, serverNonce, fingerprint) }, token);
        reply = (await ReadAsync(token))!;
        if (reply.BodyCase == Envelope.BodyOneofCase.Error) return null;
        Assert.True(exchange.VerifyConfirm(reply.Pairing.JpakeConfirm, ClientNonce, serverNonce, fingerprint));

        return (await ReadPairingAsync(token)).Complete.PairingKey.ToByteArray();
    }

    public async ValueTask DisposeAsync()
    {
        await Stream.DisposeAsync();
        _tcp.Dispose();
    }
}
