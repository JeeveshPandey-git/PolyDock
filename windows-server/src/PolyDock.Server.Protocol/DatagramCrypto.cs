using System.Buffers.Binary;
using System.Security.Cryptography;

namespace PolyDock.Server.Protocol;

/// <summary>
/// The raw AEAD layout. Internal because the caller picks the sequence number:
/// production code goes through <see cref="DatagramSealer"/>, which never reuses one.
/// </summary>
internal static class DatagramCrypto
{
    public const int NonceSize = 12;

    /// <summary>stream type (1) || stream id (1) || 0 x 6 || sequence (4).</summary>
    public static void WriteNonce(in DatagramHeader header, Span<byte> nonce)
    {
        nonce[..NonceSize].Clear();
        nonce[0] = (byte)header.StreamType;
        nonce[1] = header.StreamId;
        BinaryPrimitives.WriteUInt32BigEndian(nonce[8..], header.Sequence);
    }

    public static int Seal(AesGcm aes, in DatagramHeader header, ReadOnlySpan<byte> payload, Span<byte> destination)
    {
        var total = DatagramHeader.Size + payload.Length + DatagramHeader.TagSize;
        header.Write(destination);

        Span<byte> nonce = stackalloc byte[NonceSize];
        WriteNonce(header, nonce);
        aes.Encrypt(
            nonce,
            payload,
            destination.Slice(DatagramHeader.Size, payload.Length),
            destination.Slice(DatagramHeader.Size + payload.Length, DatagramHeader.TagSize),
            destination[..DatagramHeader.Size]);
        return total;
    }
}
