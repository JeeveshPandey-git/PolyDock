using System.Buffers;
using System.Buffers.Binary;
using Google.Protobuf;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Protocol;

/// <summary>Control framing (PROTOCOL.md section 5): u32 big-endian length, then an Envelope.</summary>
public static class ControlFraming
{
    public const int PrefixSize = 4;
    public const int MaxMessageSize = 1024 * 1024;

    /// <summary>Callers serialise writes on one stream.</summary>
    public static async ValueTask WriteAsync(Stream stream, Envelope message, CancellationToken cancellationToken = default)
    {
        var size = message.CalculateSize();
        if (size is 0 or > MaxMessageSize)
        {
            throw new ArgumentException($"Impossible message size {size}.", nameof(message));
        }

        var frame = ArrayPool<byte>.Shared.Rent(PrefixSize + size);
        try
        {
            BinaryPrimitives.WriteUInt32BigEndian(frame, (uint)size);
            message.WriteTo(frame.AsSpan(PrefixSize, size));
            await stream.WriteAsync(frame.AsMemory(0, PrefixSize + size), cancellationToken);
            await stream.FlushAsync(cancellationToken);
        }
        finally
        {
            // Frames can carry keys (AuthOk, PairingComplete).
            ArrayPool<byte>.Shared.Return(frame, clearArray: true);
        }
    }

    /// <summary>Returns null when the peer closed cleanly between messages.</summary>
    /// <exception cref="EndOfStreamException">The stream ended inside a message.</exception>
    /// <exception cref="InvalidDataException">Impossible length or not a message. Close the connection.</exception>
    public static async ValueTask<Envelope?> ReadAsync(
        Stream stream, int maxSize = MaxMessageSize, CancellationToken cancellationToken = default)
    {
        var prefix = new byte[PrefixSize];
        var read = await stream.ReadAtLeastAsync(prefix, PrefixSize, throwOnEndOfStream: false, cancellationToken);
        if (read == 0) return null;
        if (read < PrefixSize) throw new EndOfStreamException("Stream ended inside a length prefix.");

        var length = BinaryPrimitives.ReadUInt32BigEndian(prefix);
        if (length == 0 || length > (uint)maxSize) throw new InvalidDataException($"Impossible message length {length}.");

        var buffer = ArrayPool<byte>.Shared.Rent((int)length);
        try
        {
            await stream.ReadExactlyAsync(buffer.AsMemory(0, (int)length), cancellationToken);
            return Envelope.Parser.ParseFrom(buffer.AsSpan(0, (int)length));
        }
        catch (InvalidProtocolBufferException exception)
        {
            throw new InvalidDataException("Not a control message.", exception);
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer, clearArray: true);
        }
    }
}
