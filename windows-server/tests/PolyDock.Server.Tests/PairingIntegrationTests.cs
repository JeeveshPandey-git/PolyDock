using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class PairingIntegrationTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    [Fact]
    public async Task Qr_pairing_stores_a_key_that_then_authenticates_a_session()
    {
        await using var server = TestServer.Start();
        var offer = server.Pairing.Open();

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        var reply = await phone.PairWithQrAsync(server, "phone-1", offer.QrSecret, Token);
        var complete = reply.Pairing.Complete;

        Assert.Equal(server.Identity.ServerId, complete.ServerId);
        Assert.Null(server.Pairing.Current); // used up
        Assert.Equal("Test phone", Assert.Single(server.Devices.List()).Name);

        await using var control = await TestPhone.ConnectAsync(server, Token);
        var ok = await control.AuthenticateAsync(
            server, ConnectionRole.Control, "phone-1", complete.PairingKey.ToByteArray(), Token);
        Assert.NotNull(ok);
        Assert.Equal(32, ok.UdpSecret.Length);
    }

    [Fact]
    public async Task A_wrong_qr_secret_is_refused()
    {
        await using var server = TestServer.Start();
        server.Pairing.Open();

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        var reply = await phone.PairWithQrAsync(server, "phone-1", new byte[16], Token);

        Assert.Equal(ErrorCode.PairingFailed, reply.Error.Code);
        Assert.Empty(server.Devices.List());
        Assert.NotNull(server.Pairing.Current);
    }

    [Fact]
    public async Task Pin_pairing_with_the_right_pin_succeeds()
    {
        await using var server = TestServer.Start();
        var offer = server.Pairing.Open();

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        var key = await phone.PairWithPinAsync(server, "phone-1", offer.Pin, Token);

        Assert.NotNull(key);
        Assert.True(server.Devices.TryGetKey("phone-1", out var stored));
        Assert.Equal(stored, key);
    }

    [Fact]
    public async Task Three_wrong_pins_invalidate_the_pin()
    {
        await using var server = TestServer.Start();
        var offer = server.Pairing.Open();
        var wrong = offer.Pin == "000000" ? "000001" : "000000";

        for (var attempt = 0; attempt < 3; attempt++)
        {
            await using var phone = await TestPhone.ConnectAsync(server, Token);
            Assert.Null(await phone.PairWithPinAsync(server, "phone-1", wrong, Token));
        }

        await using var last = await TestPhone.ConnectAsync(server, Token);
        Assert.Null(await last.PairWithPinAsync(server, "phone-1", offer.Pin, Token));
        Assert.Empty(server.Devices.List());
    }

    [Fact]
    public async Task Pairing_is_refused_while_the_screen_is_closed()
    {
        await using var server = TestServer.Start();

        await using var phone = await TestPhone.ConnectAsync(server, Token);
        await phone.HelloAsync(ConnectionRole.Pairing, "phone-1", Token);
        var reply = await phone.ReadAsync(Token);

        Assert.Equal(ErrorCode.PairingClosed, reply!.Error.Code);
    }
}
