using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Input;

/// <summary>
/// Touchpad, keyboard and presentation remote (PROTOCOL.md section 9). Everything a phone
/// holds down is tracked and released when its session stops, when it asks, when the safety
/// toggle is switched off and at shutdown. Thread safe.
/// </summary>
public sealed class InputModule(IInputInjector injector, bool enabled = true) : IFeatureModule
{
    public const string ModuleId = "input";
    public const int MaxTextLength = 1024;

    public const InputCapability Capabilities = InputCapability.Pointer | InputCapability.Scroll
        | InputCapability.Keyboard | InputCapability.Text | InputCapability.Presentation;

    private sealed class Client(IModuleSession session)
    {
        public IModuleSession Session { get; } = session;

        public HashSet<PointerButton> Buttons { get; } = [];

        public HashSet<ushort> Keys { get; } = [];

        // Motion smaller than a pixel, kept until it adds up to one.
        public int RemainderX;
        public int RemainderY;
    }

    /// <summary>Guards the clients, the toggle and the order of injected events.</summary>
    private readonly Lock _lock = new();

    private readonly Dictionary<uint, Client> _clients = [];
    private volatile bool _enabled = enabled;

    public string Id => ModuleId;

    public IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages { get; } = [Envelope.BodyOneofCase.Input];

    public IReadOnlyCollection<StreamType> Streams { get; } = [StreamType.PointerMotion];

    /// <summary>The safety toggle.</summary>
    public bool Enabled => _enabled;

    public ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken) =>
        ValueTask.FromResult(FeatureAvailability.Ready);

    /// <summary>Switching off releases everything at once. Phones are told either way.</summary>
    public async ValueTask SetEnabledAsync(bool value)
    {
        List<IModuleSession> sessions;
        lock (_lock)
        {
            if (_enabled == value) return;
            _enabled = value;
            if (!value)
            {
                foreach (var client in _clients.Values) Release(client);
            }

            sessions = [.. _clients.Values.Select(c => c.Session)];
        }

        foreach (var session in sessions)
        {
            try
            {
                await session.SendAsync(State(), session.Ended);
            }
            catch (OperationCanceledException)
            {
            }
        }
    }

    public ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        lock (_lock) _clients[session.Id] = new Client(session);
        return session.SendAsync(State(), cancellationToken);
    }

    public ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        lock (_lock)
        {
            if (_clients.Remove(session.Id, out var client)) Release(client);
        }

        return ValueTask.CompletedTask;
    }

    public ValueTask OnControlAsync(IModuleSession session, Envelope message, CancellationToken cancellationToken)
    {
        var input = message.Input;
        lock (_lock)
        {
            if (!_clients.TryGetValue(session.Id, out var client)) return ValueTask.CompletedTask;
            if (input.EventCase == InputMessage.EventOneofCase.ReleaseAll)
            {
                Release(client);
                return ValueTask.CompletedTask;
            }

            if (!_enabled) return ValueTask.CompletedTask;
            switch (input.EventCase)
            {
                case InputMessage.EventOneofCase.PointerButton:
                    OnButton(client, input.PointerButton);
                    break;
                case InputMessage.EventOneofCase.Key:
                    OnKey(client, input.Key);
                    break;
                case InputMessage.EventOneofCase.Text:
                    OnText(input.Text.Text);
                    break;
                case InputMessage.EventOneofCase.Presentation:
                    OnPresentation(input.Presentation.Action);
                    break;
            }
        }

        return ValueTask.CompletedTask;
    }

    public void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload)
    {
        if (header.StreamType != StreamType.PointerMotion) return;
        if (!PointerMotion.TryRead(payload, out var motion)) return;

        lock (_lock)
        {
            if (!_enabled || !_clients.TryGetValue(session.Id, out var client)) return;

            var x = client.RemainderX + motion.Dx;
            var y = client.RemainderY + motion.Dy;
            var dx = x / PointerMotion.UnitsPerPixel;
            var dy = y / PointerMotion.UnitsPerPixel;
            client.RemainderX = x - (dx * PointerMotion.UnitsPerPixel);
            client.RemainderY = y - (dy * PointerMotion.UnitsPerPixel);

            if (dx != 0 || dy != 0) injector.MoveMouse(dx, dy);
            if (motion.ScrollX != 0 || motion.ScrollY != 0) injector.Scroll(motion.ScrollX, motion.ScrollY);
        }
    }

    public ValueTask DisposeAsync()
    {
        lock (_lock)
        {
            foreach (var client in _clients.Values) Release(client);
            _clients.Clear();
        }

        return ValueTask.CompletedTask;
    }

    private Envelope State() => new()
    {
        Input = new InputMessage
        {
            State = new InputState { Enabled = _enabled, Capabilities = (uint)Capabilities },
        },
    };

    // Everything below is called with the lock held.

    private bool ButtonHeld(PointerButton button) => _clients.Values.Any(c => c.Buttons.Contains(button));

    private bool KeyHeld(ushort key) => _clients.Values.Any(c => c.Keys.Contains(key));

    private void OnButton(Client client, InputPointerButton message)
    {
        var button = message.Button;
        if (button is not (PointerButton.Left or PointerButton.Right or PointerButton.Middle)) return;

        switch (message.Action)
        {
            case InputAction.Tap when !ButtonHeld(button):
                injector.Button(button, true);
                injector.Button(button, false);
                break;
            case InputAction.Down:
                var alreadyDown = ButtonHeld(button);
                if (client.Buttons.Add(button) && !alreadyDown) injector.Button(button, true);
                break;
            case InputAction.Up:
                if (client.Buttons.Remove(button) && !ButtonHeld(button)) injector.Button(button, false);
                break;
        }
    }

    private void OnKey(Client client, InputKey message)
    {
        var mapped = message.TargetCase switch
        {
            InputKey.TargetOneofCase.Key => VirtualKeys.From(message.Key),
            InputKey.TargetOneofCase.Character => VirtualKeys.FromCharacter(message.Character),
            _ => null,
        };
        if (mapped is not { } key) return;

        switch (message.Action)
        {
            case InputAction.Tap when !KeyHeld(key):
                TapWith(key, (InputModifier)message.Modifiers);
                break;
            case InputAction.Down:
                var alreadyDown = KeyHeld(key);
                if (client.Keys.Add(key) && !alreadyDown) injector.Key(key, true);
                break;
            case InputAction.Up:
                if (client.Keys.Remove(key) && !KeyHeld(key)) injector.Key(key, false);
                break;
        }
    }

    /// <summary>A modifier that is already held stays held afterwards.</summary>
    private void TapWith(ushort key, InputModifier modifiers)
    {
        Span<ushort> pressed = stackalloc ushort[4];
        var count = 0;
        ReadOnlySpan<(InputModifier Flag, ushort Key)> order =
        [
            (InputModifier.Control, VirtualKeys.Control),
            (InputModifier.Alt, VirtualKeys.Alt),
            (InputModifier.Shift, VirtualKeys.Shift),
            (InputModifier.Meta, VirtualKeys.LeftWindows),
        ];

        foreach (var (flag, modifier) in order)
        {
            if ((modifiers & flag) == 0 || modifier == key || KeyHeld(modifier)) continue;
            injector.Key(modifier, true);
            pressed[count++] = modifier;
        }

        Tap(key);
        while (count > 0) injector.Key(pressed[--count], false);
    }

    private void Tap(ushort key)
    {
        injector.Key(key, true);
        injector.Key(key, false);
    }

    private void OnText(string text)
    {
        var length = Math.Min(text.Length, MaxTextLength);
        for (var i = 0; i < length; i++)
        {
            var unit = text[i];
            if (unit == '\n') Tap(VirtualKeys.Enter);
            else if (unit == '\t') Tap(VirtualKeys.Tab);
            else if (!char.IsControl(unit))
            {
                injector.Unicode(unit, true);
                injector.Unicode(unit, false);
            }
        }
    }

    /// <summary>The keys PowerPoint and most slide viewers use.</summary>
    private void OnPresentation(PresentationAction action)
    {
        ushort? key = action switch
        {
            PresentationAction.Next => VirtualKeys.PageDown,
            PresentationAction.Previous => VirtualKeys.PageUp,
            PresentationAction.Start => VirtualKeys.F5,
            PresentationAction.End => VirtualKeys.Escape,
            PresentationAction.BlackScreen => VirtualKeys.B,
            PresentationAction.WhiteScreen => VirtualKeys.W,
            _ => null,
        };
        if (key is { } one && !KeyHeld(one)) Tap(one);
    }

    private void Release(Client client)
    {
        // Removed one at a time, so "held by anyone" is answered correctly.
        foreach (var button in client.Buttons.ToArray())
        {
            client.Buttons.Remove(button);
            if (!ButtonHeld(button)) injector.Button(button, false);
        }

        foreach (var key in client.Keys.ToArray())
        {
            client.Keys.Remove(key);
            if (!KeyHeld(key)) injector.Key(key, false);
        }

        client.RemainderX = 0;
        client.RemainderY = 0;
    }
}
