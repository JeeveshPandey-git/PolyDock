using System.Security.Cryptography;
using System.Text;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Protocol;

/// <summary>Session authentication (PROTOCOL.md section 4).</summary>
public static class SessionAuth
{
    public const int NonceSize = 32;
    public const int KeySize = 32;
    public const int MacSize = 32;
    public const int FingerprintSize = 32;

    public static byte[] Transcript(
        ConnectionRole role,
        string deviceId,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> serverNonce,
        uint clientProtocolVersion,
        uint serverProtocolVersion,
        ReadOnlySpan<byte> certificateFingerprint) =>
        LengthPrefixed.Sha256(
            LengthPrefixed.UInt32((uint)role),
            Encoding.UTF8.GetBytes(deviceId),
            clientNonce.ToArray(),
            serverNonce.ToArray(),
            LengthPrefixed.UInt32(clientProtocolVersion),
            LengthPrefixed.UInt32(serverProtocolVersion),
            certificateFingerprint.ToArray());

    public static byte[] ClientMac(ReadOnlySpan<byte> pairingKey, ReadOnlySpan<byte> transcript) =>
        Mac(pairingKey, "client"u8, transcript);

    public static byte[] ServerMac(ReadOnlySpan<byte> pairingKey, ReadOnlySpan<byte> transcript) =>
        Mac(pairingKey, "server"u8, transcript);

    private static byte[] Mac(ReadOnlySpan<byte> key, ReadOnlySpan<byte> label, ReadOnlySpan<byte> transcript)
    {
        Span<byte> input = stackalloc byte[label.Length + transcript.Length];
        label.CopyTo(input);
        transcript.CopyTo(input[label.Length..]);
        return HMACSHA256.HashData(key, input);
    }
}
