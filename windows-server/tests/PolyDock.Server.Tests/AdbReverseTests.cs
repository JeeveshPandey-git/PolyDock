using PolyDock.Server.Transport;

namespace PolyDock.Server.Tests;

public class AdbReverseTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    private const string Listing = """
        * daemon started successfully
        List of devices attached
        R58M123ABC             device usb:1-4 product:p model:Pixel_9 device:x transport_id:1
        emulator-5554          offline
        ZY22XYZ                unauthorized transport_id:3

        """;

    private sealed class FakeRunner(string listing) : IProcessRunner
    {
        public List<string> Calls { get; } = [];

        public Task<ProcessResult> RunAsync(
            string fileName, IReadOnlyList<string> arguments, bool captureOutput, CancellationToken cancellationToken)
        {
            var call = string.Join(' ', arguments);
            Calls.Add(captureOutput ? call : call + " (no pipes)");
            return Task.FromResult(new ProcessResult(0, call == "devices -l" ? listing : "", ""));
        }
    }

    [Fact]
    public void Device_listing_is_parsed()
    {
        var devices = AdbReverse.ParseDevices(Listing.ReplaceLineEndings("\r\n"));

        Assert.Equal(3, devices.Count);
        Assert.Equal(new AdbDevice("R58M123ABC", "device", "Pixel 9"), devices[0]);
        Assert.Equal("unauthorized", devices[2].State);
    }

    [Fact]
    public async Task Forwards_the_port_on_authorised_devices_only_and_removes_it_again()
    {
        var runner = new FakeRunner(Listing);
        var adb = new AdbReverse(() => "adb", runner, hostPort: 50000);

        var status = await adb.RefreshAsync(Token);
        await adb.RemoveAsync(Token);

        Assert.Equal(UsbState.Ready, status.State);
        Assert.Contains("Pixel 9", status.Message);
        Assert.Equal(
            [
                "start-server (no pipes)",
                "devices -l",
                "-s R58M123ABC reverse tcp:47810 tcp:50000",
                "-s R58M123ABC reverse --remove tcp:47810",
            ],
            runner.Calls);
    }

    [Theory]
    [InlineData("List of devices attached\n", UsbState.NoDevice)]
    [InlineData("List of devices attached\nZY22XYZ unauthorized\n", UsbState.NotAuthorized)]
    public async Task Reports_why_usb_is_not_ready(string listing, UsbState expected)
    {
        var adb = new AdbReverse(() => "adb", new FakeRunner(listing), 47810);

        Assert.Equal(expected, (await adb.RefreshAsync(Token)).State);
    }

    [Fact]
    public async Task Reports_a_missing_adb()
    {
        var adb = new AdbReverse(() => null, new FakeRunner(""), 47810);

        Assert.Equal(UsbState.AdbNotFound, (await adb.RefreshAsync(Token)).State);
    }
}

public class LocalAddressTests
{
    [Theory]
    [InlineData("127.0.0.1", true)]
    [InlineData("::1", true)]
    [InlineData("192.168.1.9", true)]
    [InlineData("::ffff:10.1.2.3", true)]
    [InlineData("172.31.0.1", true)]
    [InlineData("100.64.0.1", true)]
    [InlineData("fe80::1", true)]
    [InlineData("fd00::1", true)]
    [InlineData("172.32.0.1", false)]
    [InlineData("8.8.8.8", false)]
    [InlineData("2001:4860:4860::8888", false)]
    public void Only_local_ranges_are_accepted(string address, bool expected) =>
        Assert.Equal(expected, LocalAddresses.IsLocal(System.Net.IPAddress.Parse(address)));
}
