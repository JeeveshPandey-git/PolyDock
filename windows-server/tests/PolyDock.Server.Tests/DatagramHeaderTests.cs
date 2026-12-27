namespace PolyDock.Server.Tests;

public class DatagramHeaderTests
{
    [Theory]
    [InlineData("pointer")]
    [InlineData("video")]
    [InlineData("keepalive")]
    public void Write_matches_golden_header(string name)
    {
        var bytes = new byte[DatagramHeader.Size];

        Vectors.Datagram.Header(name).Write(bytes);

        Assert.Equal(Vectors.Datagram.Bytes($"{name}.header"), bytes);
    }

    [Theory]
    [InlineData("pointer")]
    [InlineData("video")]
    [InlineData("keepalive")]
    public void TryParse_reads_golden_header(string name)
    {
        var parsed = DatagramHeader.TryParse(Vectors.Datagram.Bytes($"{name}.datagram"), out var header);

        Assert.True(parsed);
        Assert.Equal(Vectors.Datagram.Header(name), header);
    }

    // Offsets refer to PROTOCOL.md section 6.
    [Theory]
    [InlineData(0, 0x00)]   // magic
    [InlineData(3, 0x55)]   // unknown stream type
    [InlineData(4, 0x08)]   // unknown flag bit
    [InlineData(7, 0x09)]   // payload length disagrees with datagram length
    [InlineData(27, 0x00)]  // fragment count 0
    [InlineData(25, 0x01)]  // fragment index not below count
    public void TryParse_rejects_a_corrupt_field(int offset, int value)
    {
        var datagram = Vectors.Datagram.Bytes("pointer.datagram");
        datagram[offset] = (byte)value;

        Assert.False(DatagramHeader.TryParse(datagram, out _));
    }

    [Theory]
    [InlineData(0)]
    [InlineData(43)]
    [InlineData(1201)]
    public void TryParse_rejects_a_bad_datagram_length(int length)
    {
        var datagram = new byte[length];
        Vectors.Datagram.Bytes("keepalive.datagram").AsSpan(0, Math.Min(length, 28)).CopyTo(datagram);

        Assert.False(DatagramHeader.TryParse(datagram, out _));
    }
}
