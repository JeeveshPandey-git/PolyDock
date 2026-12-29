using System.Buffers.Binary;
using System.Security.Cryptography;

namespace PolyDock.Server.Protocol;

/// <summary>
/// The canonical encoding for everything PolyDock hashes or MACs: each field is a
/// u32 big-endian length followed by the bytes (PROTOCOL.md section 3.3).
/// </summary>
internal static class LengthPrefixed
{
    public static byte[] Sha256(params ReadOnlySpan<byte[]> fields)
    {
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        Append(hash, fields);
        return hash.GetHashAndReset();
    }

    public static byte[] HmacSha256(ReadOnlySpan<byte> key, params ReadOnlySpan<byte[]> fields)
    {
        using var hash = IncrementalHash.CreateHMAC(HashAlgorithmName.SHA256, key);
        Append(hash, fields);
        return hash.GetHashAndReset();
    }

    public static byte[] UInt32(uint value)
    {
        var bytes = new byte[4];
        BinaryPrimitives.WriteUInt32BigEndian(bytes, value);
        return bytes;
    }

    private static void Append(IncrementalHash hash, ReadOnlySpan<byte[]> fields)
    {
        Span<byte> length = stackalloc byte[4];
        foreach (var field in fields)
        {
            BinaryPrimitives.WriteUInt32BigEndian(length, (uint)field.Length);
            hash.AppendData(length);
            hash.AppendData(field);
        }
    }
}
