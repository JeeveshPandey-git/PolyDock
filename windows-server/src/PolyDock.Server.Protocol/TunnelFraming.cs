using System.Buffers;
using System.Buffers.Binary;

namespace PolyDock.Server.Protocol;

/// <summary>
/// USB tunnel framing (PROTOCOL.md section 7): u16 big-endian length, then the datagram,
/// still encrypted. Callers serialise writes and authenticate the connection first.
/// </summary>
public static class TunnelFraming
{
    public const int PrefixSize = 2;
    public const int MinDatagramSize = DatagramHeader.Size + DatagramHeader.TagSize;

    public static async ValueTask WriteAsync(
        Stream stream, ReadOnlyMemory<byte> datagram, CancellationToken cancellationToken = default)
    {
        if (!IsValidLength(datagram.Length))
        {
            throw new ArgumentException($"Not a datagram: {datagram.Length} bytes.", nameof(datagram));
        }

        // One write per frame, so TCP_NODELAY does not send the prefix on its own.
        var frame = ArrayPool<byte>.Shared.Rent(PrefixSize + datagram.Length);
        try
        {
            BinaryPrimitives.WriteUInt16BigEndian(frame, (ushort)datagram.Length);
            datagram.CopyTo(frame.AsMemory(PrefixSize));
            await stream.WriteAsync(frame.AsMemory(0, PrefixSize + datagram.Length), cancellationToken);
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(frame);
        }
    }

    /// <summary>
    /// Reads one datagram into <paramref name="buffer"/> and returns its length,
    /// or 0 when the peer closed cleanly between frames.
    /// </summary>
    /// <exception cref="EndOfStreamException">The stream ended inside a frame.</exception>
    /// <exception cref="InvalidDataException">Impossible length. Close the connection.</exception>
    public static async ValueTask<int> ReadAsync(
        Stream stream, Memory<byte> buffer, CancellationToken cancellationToken = default)
    {
        if (buffer.Length < DatagramHeader.MaxDatagramSize)
        {
            throw new ArgumentException("Buffer must hold a maximum-size datagram.", nameof(buffer));
        }

        var read = await stream.ReadAtLeastAsync(
            buffer[..PrefixSize], PrefixSize, throwOnEndOfStream: false, cancellationToken);
        if (read == 0) return 0;
        if (read < PrefixSize) throw new EndOfStreamException("Stream ended inside a length prefix.");

        int length = BinaryPrimitives.ReadUInt16BigEndian(buffer.Span);
        if (!IsValidLength(length)) throw new InvalidDataException($"Impossible frame length {length}.");

        await stream.ReadExactlyAsync(buffer[..length], cancellationToken);
        return length;
    }

    private static bool IsValidLength(int length) =>
        length is >= MinDatagramSize and <= DatagramHeader.MaxDatagramSize;
}
