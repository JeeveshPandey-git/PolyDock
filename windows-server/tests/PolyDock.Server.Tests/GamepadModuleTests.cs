using PolyDock.Server.Modules;
using PolyDock.Server.Modules.Gamepad;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class GamepadModuleTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    private static readonly GamepadReport Pressed = new(GamepadButtons.A, 0, 255, 100, -100, 0, 0);

    private sealed class ManualTime : TimeProvider
    {
        private long _now;

        public override long TimestampFrequency => TimeSpan.TicksPerSecond;

        public override long GetTimestamp() => _now;

        public void Advance(int millis) => _now += TimeSpan.FromMilliseconds(millis).Ticks;

        // The tests call Tick themselves.
        public override ITimer CreateTimer(TimerCallback callback, object? state, TimeSpan due, TimeSpan period) =>
            new NoTimer();

        private sealed class NoTimer : ITimer
        {
            public bool Change(TimeSpan dueTime, TimeSpan period) => true;

            public void Dispose()
            {
            }

            public ValueTask DisposeAsync() => ValueTask.CompletedTask;
        }
    }

    private sealed class FakePad : IVirtualGamepad
    {
        public List<GamepadReport> Reports { get; } = [];

        public bool Disposed { get; private set; }

        public event Action<byte, byte>? Rumble;

        public void Submit(in GamepadReport report) => Reports.Add(report);

        public void Shake(byte large, byte small) => Rumble?.Invoke(large, small);

        public void Dispose() => Disposed = true;
    }

    private sealed class FakeBackend : IGamepadBackend
    {
        public bool Installed { get; set; } = true;

        public List<FakePad> Pads { get; } = [];

        public GamepadProbe Probe() =>
            Installed ? new GamepadProbe(true) : new GamepadProbe(false, ViGEmBackend.MissingReason);

        public IVirtualGamepad Create()
        {
            var pad = new FakePad();
            Pads.Add(pad);
            return pad;
        }
    }

    private sealed class FakeSession(uint id) : IModuleSession
    {
        public List<Envelope> Sent { get; } = [];

        public uint Id => id;

        public string DeviceId => $"phone-{id}";

        public CancellationToken Ended => CancellationToken.None;

        public GamepadStatus Status =>
            Sent.Last(m => m.Gamepad?.EventCase == GamepadMessage.EventOneofCase.Status).Gamepad.Status;

        public List<string> Rumbles => Sent
            .Where(m => m.Gamepad?.EventCase == GamepadMessage.EventOneofCase.Rumble)
            .Select(m => $"{m.Gamepad.Rumble.LargeMotor} {m.Gamepad.Rumble.SmallMotor}")
            .ToList();

        public ValueTask SendAsync(Envelope message, CancellationToken cancellationToken = default)
        {
            Sent.Add(message);
            return ValueTask.CompletedTask;
        }

        public ValueTask SendDatagramAsync(
            StreamType streamType,
            byte streamId,
            DatagramFlags flags,
            ReadOnlySpan<byte> payload,
            Memory<byte> scratch,
            CancellationToken cancellationToken = default) => ValueTask.CompletedTask;
    }

    private sealed class Rig
    {
        public FakeBackend Backend { get; } = new();

        public ManualTime Time { get; } = new();

        public GamepadModule Module { get; }

        public ModuleHost Host { get; } = new();

        public FakeSession Phone { get; } = new(1);

        public Rig()
        {
            Module = new GamepadModule(Backend, time: Time);
            Host.Register(Module);
        }

        public FakePad Pad => Backend.Pads[^1];

        public async Task<Rig> OpenAsync(bool attach = true)
        {
            await Host.OpenAsync(Phone, Token);
            if (attach) await AttachAsync();
            return this;
        }

        public Task AttachAsync() => SendAsync(new GamepadMessage { Attach = new GamepadAttach() });

        public async Task SendAsync(GamepadMessage message) =>
            Assert.True(await Host.DispatchControlAsync(Phone, new Envelope { Gamepad = message }, Token));

        public void State(uint sequence, GamepadReport report)
        {
            var payload = new byte[GamepadReport.Size];
            report.Write(payload, sequence);
            var header = new DatagramHeader(
                AppVersion.ProtocolVersion, StreamType.ControllerState, DatagramFlags.None, 0,
                (ushort)payload.Length, 1, sequence, 0, 0, 1);
            Assert.True(Host.DispatchDatagram(Phone, header, payload));
        }
    }

    [Fact]
    public async Task State_reaches_the_controller_and_old_packets_are_dropped()
    {
        var rig = await new Rig().OpenAsync();

        rig.State(5, Pressed);
        rig.State(4, default);
        rig.State(5, default);

        Assert.Equal(GamepadDriverState.Attached, rig.Phone.Status.State);
        Assert.Equal(new[] { default, Pressed }, rig.Pad.Reports);
    }

    [Fact]
    public async Task The_sequence_may_wrap()
    {
        var rig = await new Rig().OpenAsync();

        rig.State(uint.MaxValue, Pressed);
        rig.State(0, default);

        Assert.Equal(new[] { default, Pressed, default }, rig.Pad.Reports);
    }

    [Fact]
    public async Task Silence_neutralises_the_controller()
    {
        var rig = await new Rig().OpenAsync();
        rig.State(1, Pressed);

        rig.Time.Advance(199);
        rig.Module.Tick();
        Assert.Equal(Pressed, rig.Pad.Reports[^1]);

        rig.Time.Advance(1);
        rig.Module.Tick();
        Assert.Equal(default, rig.Pad.Reports[^1]);
    }

    [Theory]
    [InlineData("detach")]
    [InlineData("disconnect")]
    [InlineData("disable")]
    [InlineData("dispose")]
    public async Task The_controller_is_neutralised_and_unplugged(string how)
    {
        var rig = await new Rig().OpenAsync();
        rig.State(1, Pressed);

        switch (how)
        {
            case "detach":
                await rig.SendAsync(new GamepadMessage { Detach = new GamepadDetach() });
                break;
            case "disconnect":
                await rig.Host.CloseAsync(rig.Phone);
                break;
            case "disable":
                await rig.Module.SetEnabledAsync(false);
                Assert.Equal(GamepadDriverState.Disabled, rig.Phone.Status.State);
                break;
            case "dispose":
                await rig.Host.DisposeAsync();
                break;
        }

        Assert.Equal(default, rig.Pad.Reports[^1]);
        Assert.True(rig.Pad.Disposed);
        Assert.Equal(0, rig.Module.AttachedCount);
    }

    [Fact]
    public async Task A_disabled_module_does_not_plug_in()
    {
        var rig = new Rig();
        await rig.Module.SetEnabledAsync(false);

        await rig.OpenAsync();

        Assert.Empty(rig.Backend.Pads);
        Assert.Equal(GamepadDriverState.Disabled, rig.Phone.Status.State);
    }

    [Fact]
    public async Task A_missing_driver_is_reported_and_noticed_when_installed()
    {
        var rig = new Rig();
        rig.Backend.Installed = false;

        await rig.OpenAsync();

        Assert.Empty(rig.Backend.Pads);
        Assert.Equal(GamepadDriverState.DriverMissing, rig.Phone.Status.State);
        Assert.Equal(ViGEmBackend.MissingReason, rig.Phone.Status.Reason);
        var availability = rig.Host.Availability(GamepadModule.ModuleId)!;
        Assert.Equal(FeatureState.Degraded, availability.State);

        rig.Backend.Installed = true;
        rig.Time.Advance(5_000);
        rig.Module.Tick();

        Assert.Equal(GamepadDriverState.Ready, rig.Phone.Status.State);
    }

    [Fact]
    public async Task Rumble_is_throttled_and_the_stop_is_never_lost()
    {
        var rig = await new Rig().OpenAsync();

        rig.Pad.Shake(200, 10);
        rig.Pad.Shake(100, 10);
        rig.Pad.Shake(0, 0);
        Assert.Equal(new[] { "200 10" }, rig.Phone.Rumbles);

        rig.Time.Advance(30);
        rig.Module.Tick();

        Assert.Equal(new[] { "200 10", "0 0" }, rig.Phone.Rumbles);
    }
}
