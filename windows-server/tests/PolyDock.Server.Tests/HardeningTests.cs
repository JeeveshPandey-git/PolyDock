using System.Net;
using PolyDock.Server.Transport;

namespace PolyDock.Server.Tests;

public class HardeningTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    [Fact]
    public void The_txt_record_advertises_the_udp_port()
    {
        var (keys, values) = DiscoveryRecords.Txt("abc", 1, "0.1.0-alpha", 50123);

        Assert.Equal(new[] { "id", "pv", "ver", "udp" }, keys);
        Assert.Equal(new[] { "abc", "1", "0.1.0-alpha", "50123" }, values);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(65536)]
    public void The_txt_record_refuses_an_impossible_udp_port(int port) =>
        Assert.Throws<ArgumentOutOfRangeException>(() => DiscoveryRecords.Txt("abc", 1, "0.1.0-alpha", port));

    [Fact]
    public async Task One_address_cannot_take_every_unauthenticated_slot()
    {
        await using var server = TestServer.Start();
        var held = new List<TestPhone>();
        try
        {
            for (var i = 0; i < 4; i++) held.Add(await TestPhone.ConnectAsync(server, Token));

            await Assert.ThrowsAnyAsync<Exception>(
                () => TestPhone.ConnectAsync(server, Token).WaitAsync(TimeSpan.FromSeconds(3), Token));
        }
        finally
        {
            foreach (var phone in held) await phone.DisposeAsync();
        }
    }

    [Fact]
    public void Authenticated_or_closed_connections_free_their_slot()
    {
        var pending = new PendingConnections(maxTotal: 3, maxPerAddress: 2);
        var first = IPAddress.Parse("192.168.1.10");
        var second = IPAddress.Parse("192.168.1.11");

        Assert.True(pending.TryAcquire(first));
        Assert.True(pending.TryAcquire(first));
        Assert.False(pending.TryAcquire(first));
        Assert.True(pending.TryAcquire(second));
        Assert.False(pending.TryAcquire(second)); // the total

        pending.Release(first);

        Assert.True(pending.TryAcquire(second));
    }
}
