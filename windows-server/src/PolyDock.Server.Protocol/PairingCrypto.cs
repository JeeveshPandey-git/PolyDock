using System.Text;

namespace PolyDock.Server.Protocol;

/// <summary>
/// The PolyDock-specific parts of pairing (PROTOCOL.md section 3). J-PAKE itself comes
/// from BouncyCastle; these bind it, and the QR proof, to the TLS certificate.
/// </summary>
public static class PairingCrypto
{
    public const int QrSecretSize = 16;
    public const string PhoneRole = "phone";
    public const string PcRole = "pc";

    public static string PhoneParticipantId(string deviceId) => "polydock-phone:" + deviceId;

    public static string PcParticipantId(string serverId) => "polydock-pc:" + serverId;

    public static byte[] QrProof(
        ReadOnlySpan<byte> qrSecret,
        string deviceId,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> serverNonce,
        ReadOnlySpan<byte> certificateFingerprint) =>
        LengthPrefixed.HmacSha256(
            qrSecret,
            Utf8("polydock pair qr"),
            Utf8(deviceId),
            clientNonce.ToArray(),
            serverNonce.ToArray(),
            certificateFingerprint.ToArray());

    /// <param name="keyingMaterial">The J-PAKE result as an unsigned big-endian integer.</param>
    public static byte[] ConfirmationKey(ReadOnlySpan<byte> keyingMaterial) =>
        LengthPrefixed.Sha256(Utf8("polydock pair jpake key"), keyingMaterial.ToArray());

    /// <param name="senderRole"><see cref="PhoneRole"/> or <see cref="PcRole"/>.</param>
    /// <param name="certificateFingerprint">The fingerprint this side saw: a relay makes them differ.</param>
    public static byte[] ConfirmationMac(
        ReadOnlySpan<byte> confirmationKey,
        string senderRole,
        string phoneParticipantId,
        string pcParticipantId,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> serverNonce,
        ReadOnlySpan<byte> certificateFingerprint) =>
        LengthPrefixed.HmacSha256(
            confirmationKey,
            Utf8(senderRole),
            Utf8(phoneParticipantId),
            Utf8(pcParticipantId),
            clientNonce.ToArray(),
            serverNonce.ToArray(),
            certificateFingerprint.ToArray());

    private static byte[] Utf8(string text) => Encoding.UTF8.GetBytes(text);
}
