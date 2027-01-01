using PolyDock.Server.Modules;
using PolyDock.Server.Modules.Input;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class InputModuleTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    private sealed class Recorder : IInputInjector
    {
        public List<string> Events { get; } = [];

        public void MoveMouse(int dx, int dy) => Events.Add($"move {dx} {dy}");

        public void Scroll(int horizontal, int vertical) => Events.Add($"scroll {horizontal} {vertical}");

        public void Button(PointerButton button, bool down) => Events.Add($"{button} {(down ? "down" : "up")}");

        public void Key(ushort virtualKey, bool down) => Events.Add($"key {virtualKey:X2} {(down ? "down" : "up")}");

        public void Unicode(char unit, bool down)
        {
            if (down) Events.Add($"char {(int)unit:X4}");
        }
    }

    private sealed class FakeSession(uint id) : IModuleSession
    {
        public List<Envelope> Sent { get; } = [];

        public uint Id => id;

        public string DeviceId => $"phone-{id}";

        public CancellationToken Ended => CancellationToken.None;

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
        public Recorder Injector { get; } = new();

        public InputModule Module { get; }

        public ModuleHost Host { get; } = new();

        public FakeSession Phone { get; } = new(1);

        public Rig()
        {
            Module = new InputModule(Injector);
            Host.Register(Module);
        }

        public async Task<Rig> OpenAsync()
        {
            await Host.OpenAsync(Phone, Token);
            return this;
        }

        public async Task SendAsync(InputMessage input, FakeSession? from = null) =>
            Assert.True(await Host.DispatchControlAsync(from ?? Phone, new Envelope { Input = input }, Token));

        public void Move(short dx, short dy, short scrollX = 0, short scrollY = 0)
        {
            var payload = new byte[PointerMotion.Size];
            new PointerMotion(dx, dy, scrollX, scrollY).Write(payload);
            var header = new DatagramHeader(
                AppVersion.ProtocolVersion, StreamType.PointerMotion, DatagramFlags.None, 0,
                (ushort)payload.Length, 1, 0, 0, 0, 1);
            Assert.True(Host.DispatchDatagram(Phone, header, payload));
        }
    }

    private static InputMessage Button(PointerButton button, InputAction action) =>
        new() { PointerButton = new InputPointerButton { Button = button, Action = action } };

    private static InputMessage Key(KeyCode key, InputAction action = InputAction.Tap, InputModifier modifiers = 0) =>
        new() { Key = new InputKey { Key = key, Action = action, Modifiers = (uint)modifiers } };

    [Fact]
    public async Task Motion_keeps_the_part_of_a_pixel_and_passes_scroll_through()
    {
        var rig = await new Rig().OpenAsync();

        rig.Move(24, -8);
        rig.Move(8, -8);
        rig.Move(0, 0, 0, -120);

        Assert.Equal(new[] { "move 1 0", "move 1 -1", "scroll 0 -120" }, rig.Injector.Events);
    }

    [Fact]
    public async Task A_shortcut_wraps_the_key_in_its_modifiers()
    {
        var rig = await new Rig().OpenAsync();

        await rig.SendAsync(new InputMessage
        {
            Key = new InputKey
            {
                Character = 'c',
                Action = InputAction.Tap,
                Modifiers = (uint)(InputModifier.Control | InputModifier.Shift),
            },
        });

        Assert.Equal(
            new[] { "key 11 down", "key 10 down", "key 43 down", "key 43 up", "key 10 up", "key 11 up" },
            rig.Injector.Events);
    }

    [Fact]
    public async Task Text_is_typed_as_unicode_with_enter_for_a_new_line()
    {
        var rig = await new Rig().OpenAsync();

        await rig.SendAsync(new InputMessage { Text = new InputText { Text = "é\r\n" } });

        Assert.Equal(new[] { "char 00E9", "key 0D down", "key 0D up" }, rig.Injector.Events);
    }

    [Theory]
    [InlineData(PresentationAction.Next, "22")]
    [InlineData(PresentationAction.Previous, "21")]
    [InlineData(PresentationAction.Start, "74")]
    [InlineData(PresentationAction.End, "1B")]
    [InlineData(PresentationAction.BlackScreen, "42")]
    [InlineData(PresentationAction.WhiteScreen, "57")]
    public async Task Presentation_commands_press_the_slide_keys(PresentationAction action, string key)
    {
        var rig = await new Rig().OpenAsync();

        await rig.SendAsync(new InputMessage { Presentation = new InputPresentation { Action = action } });

        Assert.Equal(new[] { $"key {key} down", $"key {key} up" }, rig.Injector.Events);
    }

    [Fact]
    public async Task Disconnecting_releases_everything_the_phone_held()
    {
        var rig = await new Rig().OpenAsync();
        await rig.SendAsync(Button(PointerButton.Left, InputAction.Down));
        await rig.SendAsync(Key(KeyCode.Alt, InputAction.Down));
        rig.Injector.Events.Clear();

        await rig.Host.CloseAsync(rig.Phone);

        Assert.Equal(new[] { "Left up", "key 12 up" }, rig.Injector.Events);
    }

    [Fact]
    public async Task A_button_held_by_two_phones_is_released_by_the_last()
    {
        var rig = await new Rig().OpenAsync();
        var second = new FakeSession(2);
        await rig.Host.OpenAsync(second, Token);

        await rig.SendAsync(Button(PointerButton.Left, InputAction.Down));
        await rig.SendAsync(Button(PointerButton.Left, InputAction.Down), second);
        await rig.Host.CloseAsync(rig.Phone);
        Assert.Equal(new[] { "Left down" }, rig.Injector.Events);

        await rig.Host.CloseAsync(second);
        Assert.Equal(new[] { "Left down", "Left up" }, rig.Injector.Events);
    }

    [Fact]
    public async Task The_safety_toggle_releases_ignores_and_tells_the_phone()
    {
        var rig = await new Rig().OpenAsync();
        await rig.SendAsync(Button(PointerButton.Right, InputAction.Down));

        await rig.Module.SetEnabledAsync(false);
        await rig.SendAsync(Key(KeyCode.Escape));
        rig.Move(160, 160);

        Assert.Equal(new[] { "Right down", "Right up" }, rig.Injector.Events);
        var last = rig.Phone.Sent.Last(m => m.BodyCase == Envelope.BodyOneofCase.Input);
        Assert.False(last.Input.State.Enabled);
    }

    [Fact]
    public async Task The_phone_is_told_the_state_and_capabilities_at_the_start()
    {
        var rig = await new Rig().OpenAsync();

        var state = rig.Phone.Sent[0].Input.State;
        Assert.True(state.Enabled);
        Assert.Equal(31u, state.Capabilities);
    }

    [Theory]
    [InlineData(VirtualKeys.PageUp, true)]
    [InlineData(VirtualKeys.Delete, true)]
    [InlineData(VirtualKeys.Enter, false)]
    public void Navigation_keys_are_marked_extended(ushort key, bool extended)
    {
        Assert.Equal(extended, VirtualKeys.IsExtended(key));
    }

    [Fact]
    public async Task Dropping_the_connection_to_a_real_server_releases_the_button()
    {
        var injector = new Recorder();
        await using var host = new ModuleHost();
        host.Register(new InputModule(injector));
        await using var server = TestServer.Start(modules: host);
        var key = server.Trust("phone-1");
        var phone = await TestPhone.ConnectAsync(server, Token);
        await phone.AuthenticateAsync(server, ConnectionRole.Control, "phone-1", key, Token);

        await phone.SendAsync(new Envelope { Input = Button(PointerButton.Left, InputAction.Down) }, Token);
        await WaitFor(() => injector.Events.Contains("Left down"));
        await phone.DisposeAsync();

        await WaitFor(() => injector.Events.Contains("Left up"));
    }

    private static async Task WaitFor(Func<bool> condition)
    {
        for (var i = 0; i < 200 && !condition(); i++) await Task.Delay(25, Token);
        Assert.True(condition());
    }
}
