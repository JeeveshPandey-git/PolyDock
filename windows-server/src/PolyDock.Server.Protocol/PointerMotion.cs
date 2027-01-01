using System.Buffers.Binary;

namespace PolyDock.Server.Protocol;

/// <summary>
/// The POINTER_MOTION payload (PROTOCOL.md section 6.2). Motion is in 1/16 pixel with right
/// and down positive. Scroll is in wheel units (120 per notch) with right and up positive.
/// </summary>
public readonly record struct PointerMotion(short Dx, short Dy, short ScrollX, short ScrollY)
{
    public const int Size = 8;
    public const int UnitsPerPixel = 16;

    public void Write(Span<byte> destination)
    {
        BinaryPrimitives.WriteInt16BigEndian(destination, Dx);
        BinaryPrimitives.WriteInt16BigEndian(destination[2..], Dy);
        BinaryPrimitives.WriteInt16BigEndian(destination[4..], ScrollX);
        BinaryPrimitives.WriteInt16BigEndian(destination[6..], ScrollY);
    }

    /// <summary>False unless the payload is exactly <see cref="Size"/> bytes.</summary>
    public static bool TryRead(ReadOnlySpan<byte> payload, out PointerMotion motion)
    {
        motion = default;
        if (payload.Length != Size) return false;
        motion = new PointerMotion(
            BinaryPrimitives.ReadInt16BigEndian(payload),
            BinaryPrimitives.ReadInt16BigEndian(payload[2..]),
            BinaryPrimitives.ReadInt16BigEndian(payload[4..]),
            BinaryPrimitives.ReadInt16BigEndian(payload[6..]));
        return true;
    }
}
