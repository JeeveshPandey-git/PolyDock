using System.Net;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

/// <summary>The byte layouts Android must reproduce exactly (protocol/testvectors/auth-v1).</summary>
public class AuthVectorTests
{
    private static readonly Vectors V = Vectors.Auth;

    [Fact]
    public void Session_transcript_and_macs_match()
    {
        var transcript = SessionAuth.Transcript(
            (ConnectionRole)V.Number("role"), V.Text("deviceId"), V.Bytes("clientNonce"), V.Bytes("serverNonce"),
            (uint)V.Number("protocolVersion"), (uint)V.Number("protocolVersion"), V.Bytes("fingerprint"));

        Assert.Equal(V.Bytes("transcript"), transcript);
        Assert.Equal(V.Bytes("clientMac"), SessionAuth.ClientMac(V.Bytes("pairingKey"), transcript));
        Assert.Equal(V.Bytes("serverMac"), SessionAuth.ServerMac(V.Bytes("pairingKey"), transcript));
    }

    [Fact]
    public void Qr_proof_matches()
    {
        var proof = PairingCrypto.QrProof(
            V.Bytes("qrSecret"), V.Text("deviceId"), V.Bytes("clientNonce"), V.Bytes("serverNonce"), V.Bytes("fingerprint"));

        Assert.Equal(V.Bytes("qrProof"), proof);
    }

    [Fact]
    public void Pin_confirmation_matches()
    {
        var key = PairingCrypto.ConfirmationKey(V.Bytes("keyingMaterial"));
        byte[] Mac(string role) => PairingCrypto.ConfirmationMac(
            key, role,
            PairingCrypto.PhoneParticipantId(V.Text("deviceId")), PairingCrypto.PcParticipantId(V.Text("serverId")),
            V.Bytes("clientNonce"), V.Bytes("serverNonce"), V.Bytes("fingerprint"));

        Assert.Equal(V.Bytes("confirmationKey"), key);
        Assert.Equal(V.Bytes("phoneConfirm"), Mac(PairingCrypto.PhoneRole));
        Assert.Equal(V.Bytes("pcConfirm"), Mac(PairingCrypto.PcRole));
    }

    [Fact]
    public void Qr_text_matches_and_parses_back()
    {
        var uri = new PairingUri(
            (int)V.Number("protocolVersion"), V.Text("serverId"),
            [IPAddress.Parse("192.168.1.20"), IPAddress.Parse("10.0.0.5")], 47810,
            V.Bytes("fingerprint"), V.Bytes("qrSecret"));

        Assert.Equal(V.Text("qrText"), uri.ToString());
        Assert.True(PairingUri.TryParse(V.Text("qrText"), out var parsed));
        Assert.Equal(uri.ToString(), parsed!.ToString());
    }

    [Theory]
    [InlineData("")]
    [InlineData("https://pair?v=1")]
    [InlineData("polydock://pair?v=1&id=a&h=1.2.3.4&p=0&fp=AA&s=AA")]
    [InlineData("polydock://pair?v=1&id=a&h=1.2.3.4&p=47810&fp=!!&s=AA")]
    public void Bad_qr_text_is_rejected(string text) => Assert.False(PairingUri.TryParse(text, out _));
}
