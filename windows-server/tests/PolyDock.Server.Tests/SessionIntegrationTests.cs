using System.Net;
using System.Net.Sockets;
using PolyDock.Server.Protocol.V1;
using PolyDock.Server.Transport;

namespace PolyDock.Server.Tests;

public class SessionIntegrationTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    private static async Task<(TestPhone Phone, AuthOk Ok, byte[] Key)> OpenControlAsync(TestServer server, string deviceId)
    {
        var key = server.Trust(deviceId);
        var phone = await TestPhone.ConnectAsync(server, Token);
        var ok = await phone.AuthenticateAsync(server, ConnectionRole.Control, deviceId, key, Token);
        return (phone, ok!, key);
    }

    private static async Task WaitUntilAsync(Func<bool> condition)
    {
        for (var i = 0; i < 500 && !condition(); i++) await Task.Delay(10, Token);
        Assert.True(condition());
    }

    [Theory]
    [InlineData(0u, "Update PolyDock on your phone")]
    [InlineData(2u, "Update PolyDock on this PC")]
    public async Task A_different_protocol_version_is_refused_with_both_versions(uint phoneVersion, string advice)
    {
        await using var server = TestServer.Start();
        var key = server.Trust("phone-1");
        var seen = new TaskCompletionSource<VersionMismatchInfo>(TaskCreationOptions.RunContinuationsAsynchronously);
        server.Server.VersionMismatch += info => seen.TrySetResult(info);

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        await phone.HelloAsync(ConnectionRole.Control, "phone-1", Token, protocolVersion: phoneVersion);
        var reply = await phone.ReadAsync(Token);

        Assert.Equal(Envelope.BodyOneofCase.VersionMismatch, reply!.BodyCase);
        Assert.Equal((uint)AppVersion.ProtocolVersion, reply.VersionMismatch.ServerProtocolVersion);
        Assert.Equal(AppVersion.VersionName, reply.VersionMismatch.ServerVersionName);
        Assert.Equal(phoneVersion, reply.VersionMismatch.ClientProtocolVersion);
        Assert.Equal("9.9.9-test", reply.VersionMismatch.ClientVersionName);
        Assert.Null(await phone.ReadOrClosedAsync(Token));
        Assert.StartsWith(advice, (await seen.Task.WaitAsync(TimeSpan.FromSeconds(5), Token)).Message);
        Assert.Empty(server.Sessions.Snapshot());
        GC.KeepAlive(key);
    }

    [Fact]
    public async Task Version_is_checked_before_pairing_too()
    {
        await using var server = TestServer.Start();
        server.Pairing.Open();

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        await phone.HelloAsync(ConnectionRole.Pairing, "phone-1", Token, protocolVersion: 99);

        Assert.Equal(Envelope.BodyOneofCase.VersionMismatch, (await phone.ReadAsync(Token))!.BodyCase);
        Assert.NotNull(server.Pairing.Current);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_wrong_key_or_unknown_phone_is_closed_without_a_reply(bool known)
    {
        await using var server = TestServer.Start();
        if (known) server.Trust("phone-1");

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        var ok = await phone.AuthenticateAsync(server, ConnectionRole.Control, "phone-1", new byte[32], Token);

        Assert.Null(ok);
        Assert.Empty(server.Sessions.Snapshot());
    }

    [Fact]
    public async Task A_silent_connection_is_closed_at_the_handshake_timeout()
    {
        await using var server = TestServer.Start(handshakeTimeout: TimeSpan.FromMilliseconds(500));

        await using var phone = await TestPhone.ConnectAsync(server, Token);

        Assert.Null(await phone.ReadOrClosedAsync(Token).WaitAsync(TimeSpan.FromSeconds(5), Token));
    }

    [Fact]
    public async Task Ping_is_answered_and_unknown_requests_get_an_error()
    {
        await using var server = TestServer.Start();
        var (phone, _, _) = await OpenControlAsync(server, "phone-1");
        await using var disposing = phone;

        await phone.SendAsync(new Envelope { RequestId = 7, Ping = new Ping { SentAtUs = 1234 } }, Token);
        var pong = await phone.ReadAsync(Token);
        await phone.SendAsync(
            new Envelope { RequestId = 8, Stream = new StreamControl { Action = StreamAction.Start } }, Token);
        var error = await phone.ReadAsync(Token);

        Assert.Equal(7u, pong!.RequestId);
        Assert.Equal(1234ul, pong.Pong.PingSentAtUs);
        Assert.Equal(8u, error!.RequestId);
        Assert.Equal(ErrorCode.Unsupported, error.Error.Code);
    }

    [Fact]
    public async Task A_session_without_pings_is_ended()
    {
        await using var server = TestServer.Start(pingTimeout: TimeSpan.FromMilliseconds(500));
        var (phone, _, _) = await OpenControlAsync(server, "phone-1");
        await using var disposing = phone;

        Assert.Null(await phone.ReadOrClosedAsync(Token).WaitAsync(TimeSpan.FromSeconds(5), Token));
        await WaitUntilAsync(() => server.Sessions.Snapshot().Count == 0);
    }

    [Fact]
    public async Task Bulk_attaches_to_the_live_session_and_closes_with_it()
    {
        await using var server = TestServer.Start();
        var (control, ok, key) = await OpenControlAsync(server, "phone-1");

        await using var bulk = await TestPhone.ConnectAsync(server, Token);
        var attached = await bulk.AuthenticateAsync(
            server, ConnectionRole.Bulk, "phone-1", key, Token, ok.SessionId);

        Assert.NotNull(attached);
        Assert.Equal(ok.SessionId, attached.SessionId);
        Assert.Empty(attached.UdpSecret);

        await control.DisposeAsync();
        Assert.Null(await bulk.ReadOrClosedAsync(Token).WaitAsync(TimeSpan.FromSeconds(5), Token));
    }

    [Fact]
    public async Task Bulk_cannot_attach_to_another_phones_session()
    {
        await using var server = TestServer.Start();
        var (control, ok, _) = await OpenControlAsync(server, "phone-1");
        await using var disposing = control;
        var otherKey = server.Trust("phone-2");

        await using var bulk = await TestPhone.ConnectAsync(server, Token);

        Assert.Null(await bulk.AuthenticateAsync(
            server, ConnectionRole.Bulk, "phone-2", otherKey, Token, ok.SessionId));
    }

    [Fact]
    public async Task Removing_a_phone_ends_its_session_at_once()
    {
        await using var server = TestServer.Start();
        var (phone, _, _) = await OpenControlAsync(server, "phone-1");
        await using var disposing = phone;

        server.Devices.Remove("phone-1");

        Assert.Null(await phone.ReadOrClosedAsync(Token).WaitAsync(TimeSpan.FromSeconds(3), Token));
        await WaitUntilAsync(() => server.Sessions.Snapshot().Count == 0);
    }

    [Fact]
    public async Task A_reconnecting_phone_replaces_its_old_session()
    {
        await using var server = TestServer.Start();
        var (first, firstOk, key) = await OpenControlAsync(server, "phone-1");
        await using var disposingFirst = first;

        await using var second = await TestPhone.ConnectAsync(server, Token);
        var secondOk = await second.AuthenticateAsync(server, ConnectionRole.Control, "phone-1", key, Token);

        Assert.NotEqual(firstOk.SessionId, secondOk!.SessionId);
        Assert.Null(await first.ReadOrClosedAsync(Token).WaitAsync(TimeSpan.FromSeconds(3), Token));
        Assert.Equal(secondOk.SessionId, Assert.Single(server.Sessions.Snapshot()).Id);
    }

    [Fact]
    public async Task Udp_delivers_authentic_datagrams_once_and_ignores_the_rest()
    {
        await using var server = TestServer.Start();
        var received = new List<(StreamType Type, byte[] Payload)>();
        server.Server.DatagramReceived += (Session _, in DatagramHeader header, ReadOnlySpan<byte> payload) =>
        {
            lock (received) received.Add((header.StreamType, payload.ToArray()));
        };
        var (control, ok, _) = await OpenControlAsync(server, "phone-1");
        await using var disposing = control;

        var keys = DatagramKeys.Derive(ok.UdpSecret.Span, ok.SessionId);
        using var sealer = new DatagramSealer(keys.ClientToServer, AppVersion.ProtocolVersion, ok.SessionId);
        using var opener = new DatagramOpener(keys.ServerToClient, AppVersion.ProtocolVersion, ok.SessionId);
        using var udp = new UdpClient(AddressFamily.InterNetwork);
        udp.Connect(IPAddress.Loopback, server.Server.UdpPort);

        var datagram = new byte[DatagramHeader.MaxDatagramSize];
        var length = sealer.Seal(StreamType.PointerMotion, 0, DatagramFlags.None, 1, [1, 2, 3, 4, 5, 6, 7, 8], datagram);
        var forged = datagram[..length];
        forged[^1] ^= 1;
        await udp.SendAsync(forged, Token);
        await udp.SendAsync(datagram.AsMemory(0, length), Token);
        await udp.SendAsync(datagram.AsMemory(0, length), Token); // replay
        await udp.SendAsync(new byte[2000], Token);

        // The PC now knows where the phone is and starts sending keepalives there.
        var reply = await udp.ReceiveAsync(Token).AsTask().WaitAsync(TimeSpan.FromSeconds(5), Token);
        var plaintext = new byte[DatagramHeader.MaxDatagramSize];
        Assert.True(opener.TryOpen(reply.Buffer, plaintext, out var keepalive));
        Assert.Equal(StreamType.Keepalive, keepalive.StreamType);

        await WaitUntilAsync(() => { lock (received) return received.Count >= 1; });
        await Task.Delay(100, Token);
        lock (received)
        {
            var only = Assert.Single(received);
            Assert.Equal(StreamType.PointerMotion, only.Type);
            Assert.Equal(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }, only.Payload);
        }
    }

    [Fact]
    public async Task Usb_tunnel_carries_framed_datagrams_both_ways()
    {
        await using var server = TestServer.Start();
        var received = new TaskCompletionSource<byte[]>(TaskCreationOptions.RunContinuationsAsynchronously);
        server.Server.DatagramReceived += (Session _, in DatagramHeader header, ReadOnlySpan<byte> payload) =>
            received.TrySetResult(payload.ToArray());
        var (control, ok, key) = await OpenControlAsync(server, "phone-1");
        await using var disposing = control;

        await using var tunnel = await TestPhone.ConnectAsync(server, Token);
        Assert.NotNull(await tunnel.AuthenticateAsync(
            server, ConnectionRole.TunnelRealtime, "phone-1", key, Token, ok.SessionId));

        var keys = DatagramKeys.Derive(ok.UdpSecret.Span, ok.SessionId);
        using var sealer = new DatagramSealer(keys.ClientToServer, AppVersion.ProtocolVersion, ok.SessionId);
        using var opener = new DatagramOpener(keys.ServerToClient, AppVersion.ProtocolVersion, ok.SessionId);
        var datagram = new byte[DatagramHeader.MaxDatagramSize];
        var length = sealer.Seal(StreamType.PointerMotion, 0, DatagramFlags.None, 1, [9, 9], datagram);
        await TunnelFraming.WriteAsync(tunnel.Stream, datagram.AsMemory(0, length), Token);

        Assert.Equal(new byte[] { 9, 9 }, await received.Task.WaitAsync(TimeSpan.FromSeconds(5), Token));

        var buffer = new byte[DatagramHeader.MaxDatagramSize];
        var read = await TunnelFraming.ReadAsync(tunnel.Stream, buffer, Token)
            .AsTask().WaitAsync(TimeSpan.FromSeconds(5), Token);
        Assert.True(opener.TryOpen(buffer.AsSpan(0, read), new byte[DatagramHeader.MaxDatagramSize], out var header));
        Assert.Equal(StreamType.Keepalive, header.StreamType);
    }
}
