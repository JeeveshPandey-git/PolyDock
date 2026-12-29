using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class ControlFramingTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    [Fact]
    public async Task Messages_round_trip_and_a_clean_end_returns_null()
    {
        var stream = new MemoryStream();
        await ControlFraming.WriteAsync(stream, new Envelope { RequestId = 1, Ping = new Ping { SentAtUs = 5 } }, Token);
        await ControlFraming.WriteAsync(stream, new Envelope { RequestId = 2, Ping = new Ping { SentAtUs = 6 } }, Token);
        stream.Position = 0;

        Assert.Equal(1u, (await ControlFraming.ReadAsync(stream, cancellationToken: Token))!.RequestId);
        Assert.Equal(6ul, (await ControlFraming.ReadAsync(stream, cancellationToken: Token))!.Ping.SentAtUs);
        Assert.Null(await ControlFraming.ReadAsync(stream, cancellationToken: Token));
    }

    [Fact]
    public async Task Prefix_is_big_endian()
    {
        var stream = new MemoryStream();
        await ControlFraming.WriteAsync(stream, new Envelope { RequestId = 1 }, Token);

        Assert.Equal(new byte[] { 0, 0, 0, 2, 0x08, 0x01 }, stream.ToArray());
    }

    [Theory]
    [InlineData(new byte[] { 0, 0, 0, 0 })]
    [InlineData(new byte[] { 0xFF, 0xFF, 0xFF, 0xFF })]
    [InlineData(new byte[] { 0, 0, 0, 1, 0xFF })]
    public async Task Impossible_or_garbled_messages_are_invalid(byte[] bytes)
    {
        await Assert.ThrowsAsync<InvalidDataException>(
            async () => await ControlFraming.ReadAsync(new MemoryStream(bytes), cancellationToken: Token));
    }

    [Theory]
    [InlineData(new byte[] { 0, 0 })]
    [InlineData(new byte[] { 0, 0, 0, 9, 1 })]
    public async Task A_stream_cut_short_throws(byte[] bytes)
    {
        await Assert.ThrowsAsync<EndOfStreamException>(
            async () => await ControlFraming.ReadAsync(new MemoryStream(bytes), cancellationToken: Token));
    }
}
