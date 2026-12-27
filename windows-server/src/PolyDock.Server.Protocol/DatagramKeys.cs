using System.Buffers.Binary;
using System.Security.Cryptography;

namespace PolyDock.Server.Protocol;

public sealed record DatagramKeyPair(byte[] ClientToServer, byte[] ServerToClient);

public static class DatagramKeys
{
    public const int SecretSize = 32;
    public const int KeySize = 32;

    /// <summary>One AES-256 key per direction: HKDF-SHA256(udp_secret, salt = session_id).</summary>
    public static DatagramKeyPair Derive(ReadOnlySpan<byte> udpSecret, uint sessionId)
    {
        if (udpSecret.Length != SecretSize)
        {
            throw new ArgumentException($"The UDP secret must be {SecretSize} bytes.", nameof(udpSecret));
        }

        Span<byte> salt = stackalloc byte[4];
        BinaryPrimitives.WriteUInt32BigEndian(salt, sessionId);

        var clientToServer = new byte[KeySize];
        var serverToClient = new byte[KeySize];
        HKDF.DeriveKey(HashAlgorithmName.SHA256, udpSecret, clientToServer, salt, "polydock udp c2s"u8);
        HKDF.DeriveKey(HashAlgorithmName.SHA256, udpSecret, serverToClient, salt, "polydock udp s2c"u8);
        return new DatagramKeyPair(clientToServer, serverToClient);
    }
}
