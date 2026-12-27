namespace PolyDock.Server.Tests;

public class TunnelFramingTests
{
    private static readonly Vectors V = Vectors.Datagram;

    private static CancellationToken Token => TestContext.Current.CancellationToken;

    [Fact]
    public async Task Write_matches_golden_frame()
    {
        using var stream = new MemoryStream();

        await TunnelFraming.WriteAsync(stream, V.Bytes("pointer.datagram"), Token);

        Assert.Equal(V.Bytes("pointer.tunnelFrame"), stream.ToArray());
    }

    [Fact]
    public async Task Read_splits_back_to_back_frames_delivered_one_byte_at_a_time()
    {
        using var stream = new TrickleStream([.. V.Bytes("pointer.tunnelFrame"), .. V.Bytes("keepalive.tunnelFrame")]);
        var buffer = new byte[DatagramHeader.MaxDatagramSize];

        var first = await TunnelFraming.ReadAsync(stream, buffer, Token);
        Assert.Equal(V.Bytes("pointer.datagram"), buffer[..first]);

        var second = await TunnelFraming.ReadAsync(stream, buffer, Token);
        Assert.Equal(V.Bytes("keepalive.datagram"), buffer[..second]);

        Assert.Equal(0, await TunnelFraming.ReadAsync(stream, buffer, Token));
    }

    [Theory]
    [InlineData("00")]      // half a length prefix
    [InlineData("002c50")]  // half a datagram
    public async Task Read_reports_a_truncated_frame(string hex)
    {
        using var stream = new MemoryStream(Convert.FromHexString(hex));

        await Assert.ThrowsAsync<EndOfStreamException>(
            async () => await TunnelFraming.ReadAsync(stream, new byte[DatagramHeader.MaxDatagramSize], Token));
    }

    [Theory]
    [InlineData("0000")]
    [InlineData("002b")]  // 43: shorter than header plus tag
    [InlineData("04b1")]  // 1201
    public async Task Read_rejects_an_impossible_length(string hex)
    {
        using var stream = new MemoryStream(Convert.FromHexString(hex));

        await Assert.ThrowsAsync<InvalidDataException>(
            async () => await TunnelFraming.ReadAsync(stream, new byte[DatagramHeader.MaxDatagramSize], Token));
    }

    [Theory]
    [InlineData(43)]
    [InlineData(1201)]
    public async Task Write_refuses_an_impossible_length(int length)
    {
        using var stream = new MemoryStream();

        await Assert.ThrowsAsync<ArgumentException>(
            async () => await TunnelFraming.WriteAsync(stream, new byte[length], Token));
    }

    private sealed class TrickleStream(byte[] data) : MemoryStream(data)
    {
        public override ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default) =>
            base.ReadAsync(buffer[..Math.Min(1, buffer.Length)], cancellationToken);
    }
}
