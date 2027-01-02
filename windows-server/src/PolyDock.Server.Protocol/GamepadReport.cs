using System.Buffers.Binary;

namespace PolyDock.Server.Protocol;

[Flags]
public enum GamepadButtons : ushort
{
    None = 0,
    A = 1 << 0,
    B = 1 << 1,
    X = 1 << 2,
    Y = 1 << 3,
    LeftShoulder = 1 << 4,
    RightShoulder = 1 << 5,
    Back = 1 << 6,
    Start = 1 << 7,
    Guide = 1 << 8,
    LeftThumb = 1 << 9,
    RightThumb = 1 << 10,
    Up = 1 << 11,
    Down = 1 << 12,
    Left = 1 << 13,
    Right = 1 << 14,
}

/// <summary>
/// One Xbox 360 style snapshot, the CONTROLLER_STATE payload (PROTOCOL.md section 6.1).
/// The default value is a controller with nothing touched.
/// </summary>
public readonly record struct GamepadReport(
    GamepadButtons Buttons,
    byte LeftTrigger,
    byte RightTrigger,
    short LeftX,
    short LeftY,
    short RightX,
    short RightY)
{
    public const int Size = 16;

    private const int ButtonMask = 0x7FFF;

    public void Write(Span<byte> destination, uint sequence)
    {
        BinaryPrimitives.WriteUInt32BigEndian(destination, sequence);
        BinaryPrimitives.WriteUInt16BigEndian(destination[4..], (ushort)Buttons);
        destination[6] = LeftTrigger;
        destination[7] = RightTrigger;
        BinaryPrimitives.WriteInt16BigEndian(destination[8..], LeftX);
        BinaryPrimitives.WriteInt16BigEndian(destination[10..], LeftY);
        BinaryPrimitives.WriteInt16BigEndian(destination[12..], RightX);
        BinaryPrimitives.WriteInt16BigEndian(destination[14..], RightY);
    }

    /// <summary>False unless the payload is exactly <see cref="Size"/> bytes. Allocates nothing.</summary>
    public static bool TryRead(ReadOnlySpan<byte> payload, out uint sequence, out GamepadReport report)
    {
        sequence = 0;
        report = default;
        if (payload.Length != Size) return false;
        sequence = BinaryPrimitives.ReadUInt32BigEndian(payload);
        report = new GamepadReport(
            (GamepadButtons)(BinaryPrimitives.ReadUInt16BigEndian(payload[4..]) & ButtonMask),
            payload[6],
            payload[7],
            BinaryPrimitives.ReadInt16BigEndian(payload[8..]),
            BinaryPrimitives.ReadInt16BigEndian(payload[10..]),
            BinaryPrimitives.ReadInt16BigEndian(payload[12..]),
            BinaryPrimitives.ReadInt16BigEndian(payload[14..]));
        return true;
    }
}
