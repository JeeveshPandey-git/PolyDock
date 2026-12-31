using System.Buffers.Binary;

namespace PolyDock.Server.Protocol;

/// <summary>Stream type IDs from PROTOCOL.md section 6.</summary>
public enum StreamType : byte
{
    MicAudio = 0x01,
    SpeakerAudio = 0x02,
    WebcamVideo = 0x03,
    DisplayVideo = 0x04,
    ControllerState = 0x05,
    PointerMotion = 0x06,
    Stylus = 0x07,
    Touch = 0x08,
    LaserPointer = 0x09,
    /// <summary>Echo used by the internal diagnostic module.</summary>
    Diagnostic = 0x7E,
    Keepalive = 0x7F,
}

[Flags]
public enum DatagramFlags : byte
{
    None = 0,
    Keyframe = 0x01,
    CodecConfig = 0x02,
    Discontinuity = 0x04,
}

/// <summary>The 28-byte big-endian datagram header. It is also the AES-GCM associated data.</summary>
public readonly record struct DatagramHeader(
    byte ProtocolVersion,
    StreamType StreamType,
    DatagramFlags Flags,
    byte StreamId,
    ushort PayloadLength,
    uint SessionId,
    uint Sequence,
    ulong TimestampMicros,
    ushort FragmentIndex,
    ushort FragmentCount)
{
    public const ushort Magic = 0x5044;
    public const int Size = 28;
    public const int TagSize = 16;
    public const int MaxDatagramSize = 1200;
    public const int MaxPayloadSize = MaxDatagramSize - Size - TagSize;

    private const DatagramFlags KnownFlags =
        DatagramFlags.Keyframe | DatagramFlags.CodecConfig | DatagramFlags.Discontinuity;

    public void Write(Span<byte> destination)
    {
        BinaryPrimitives.WriteUInt16BigEndian(destination, Magic);
        destination[2] = ProtocolVersion;
        destination[3] = (byte)StreamType;
        destination[4] = (byte)Flags;
        destination[5] = StreamId;
        BinaryPrimitives.WriteUInt16BigEndian(destination[6..], PayloadLength);
        BinaryPrimitives.WriteUInt32BigEndian(destination[8..], SessionId);
        BinaryPrimitives.WriteUInt32BigEndian(destination[12..], Sequence);
        BinaryPrimitives.WriteUInt64BigEndian(destination[16..], TimestampMicros);
        BinaryPrimitives.WriteUInt16BigEndian(destination[24..], FragmentIndex);
        BinaryPrimitives.WriteUInt16BigEndian(destination[26..], FragmentCount);
    }

    /// <summary>
    /// Checks the layout of a whole datagram. This does not authenticate it:
    /// use <see cref="DatagramOpener"/> for anything received from the network.
    /// </summary>
    public static bool TryParse(ReadOnlySpan<byte> datagram, out DatagramHeader header)
    {
        header = default;
        if (datagram.Length is < Size + TagSize or > MaxDatagramSize) return false;
        if (BinaryPrimitives.ReadUInt16BigEndian(datagram) != Magic) return false;

        var parsed = new DatagramHeader(
            datagram[2],
            (StreamType)datagram[3],
            (DatagramFlags)datagram[4],
            datagram[5],
            BinaryPrimitives.ReadUInt16BigEndian(datagram[6..]),
            BinaryPrimitives.ReadUInt32BigEndian(datagram[8..]),
            BinaryPrimitives.ReadUInt32BigEndian(datagram[12..]),
            BinaryPrimitives.ReadUInt64BigEndian(datagram[16..]),
            BinaryPrimitives.ReadUInt16BigEndian(datagram[24..]),
            BinaryPrimitives.ReadUInt16BigEndian(datagram[26..]));

        if (!IsKnown(parsed.StreamType)) return false;
        if ((parsed.Flags & ~KnownFlags) != 0) return false;
        if (parsed.PayloadLength != datagram.Length - Size - TagSize) return false;
        if (parsed.FragmentIndex >= parsed.FragmentCount) return false;

        header = parsed;
        return true;
    }

    private static bool IsKnown(StreamType type) =>
        type is (>= StreamType.MicAudio and <= StreamType.LaserPointer) or StreamType.Diagnostic or StreamType.Keepalive;
}
