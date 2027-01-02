using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Gamepad;

/// <summary>
/// The virtual gamepad (PROTOCOL.md section 11): one Xbox 360 controller per attached phone.
/// A controller is neutralised and unplugged when its phone detaches or disconnects, when the
/// safety toggle is switched off and at shutdown, and neutralised after 200 ms without state.
/// Thread safe.
/// </summary>
public sealed class GamepadModule(IGamepadBackend backend, bool enabled = true, TimeProvider? time = null)
    : IFeatureModule
{
    public const string ModuleId = "gamepad";
    public const string SetupGuideId = "vigembus";

    public const GamepadCapability Capabilities = GamepadCapability.Xbox360 | GamepadCapability.Rumble;

    public static readonly TimeSpan SilenceTimeout = TimeSpan.FromMilliseconds(200);
    public static readonly TimeSpan RumbleInterval = TimeSpan.FromMilliseconds(30);
    private static readonly TimeSpan ProbeInterval = TimeSpan.FromSeconds(5);

    private sealed class Client(IModuleSession session)
    {
        public IModuleSession Session { get; } = session;

        // Guarded by the module lock.
        public IVirtualGamepad? Pad;
        public GamepadReport Last;
        public uint LastSequence;
        public bool HasSequence;
        public long LastPacket;
        public string? Error;

        // Guarded by RumbleLock, which is never held while calling into the driver.
        public Lock RumbleLock { get; } = new();

        public bool Live;
        public bool Sending;
        public byte Large;
        public byte Small;
        public byte SentLarge;
        public byte SentSmall;
        public long SentAt;
        public bool HasSent;
    }

    private readonly TimeProvider _time = time ?? TimeProvider.System;
    private readonly Lock _lock = new();
    private readonly Dictionary<uint, Client> _clients = [];
    private GamepadProbe _probe;
    private long _probedAt;
    private bool _enabled = enabled;
    private ITimer? _timer;

    public string Id => ModuleId;

    public IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages { get; } = [Envelope.BodyOneofCase.Gamepad];

    public IReadOnlyCollection<StreamType> Streams { get; } = [StreamType.ControllerState];

    /// <summary>The safety toggle.</summary>
    public bool Enabled
    {
        get
        {
            lock (_lock) return _enabled;
        }
    }

    /// <summary>The last answer from the driver.</summary>
    public GamepadProbe Driver
    {
        get
        {
            lock (_lock) return _probe;
        }
    }

    public int AttachedCount
    {
        get
        {
            lock (_lock) return _clients.Values.Count(c => c.Pad is not null);
        }
    }

    public ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken)
    {
        GamepadProbe probe;
        lock (_lock) probe = Refresh();
        _timer = _time.CreateTimer(_ => Tick(), null, RumbleInterval, RumbleInterval);

        // Degraded rather than unavailable, so the module runs, explains itself to the phone
        // and notices a driver installed later.
        return ValueTask.FromResult(probe.Available
            ? FeatureAvailability.Ready
            : new FeatureAvailability(FeatureState.Degraded, probe.Reason, SetupGuideId));
    }

    /// <summary>Switching off unplugs every controller before this returns to the caller.</summary>
    public async ValueTask SetEnabledAsync(bool value)
    {
        List<(IModuleSession Session, Envelope Status)> updates = [];
        lock (_lock)
        {
            if (_enabled == value) return;
            _enabled = value;
            foreach (var client in _clients.Values)
            {
                if (!value) Unplug(client);
                client.Error = null;
                updates.Add((client.Session, Status(client)));
            }
        }

        foreach (var (session, status) in updates) await SendAsync(session, status);
    }

    public async ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        Envelope status;
        lock (_lock)
        {
            Refresh();
            var client = new Client(session);
            _clients[session.Id] = client;
            status = Status(client);
        }

        await session.SendAsync(status, cancellationToken);
    }

    public ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        lock (_lock)
        {
            if (_clients.Remove(session.Id, out var client)) Unplug(client);
        }

        return ValueTask.CompletedTask;
    }

    public async ValueTask OnControlAsync(
        IModuleSession session, Envelope message, CancellationToken cancellationToken)
    {
        Envelope status;
        lock (_lock)
        {
            if (!_clients.TryGetValue(session.Id, out var client)) return;
            switch (message.Gamepad.EventCase)
            {
                case GamepadMessage.EventOneofCase.Attach:
                    Attach(client);
                    break;
                case GamepadMessage.EventOneofCase.Detach:
                    Unplug(client);
                    client.Error = null;
                    break;
                default:
                    return;
            }

            status = Status(client);
        }

        await session.SendAsync(status, cancellationToken);
    }

    public void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload)
    {
        if (header.StreamType != StreamType.ControllerState || header.StreamId != 0) return;
        if (!GamepadReport.TryRead(payload, out var sequence, out var report)) return;

        Client? failed = null;
        Envelope? status = null;
        lock (_lock)
        {
            if (!_clients.TryGetValue(session.Id, out var client)) return;

            // Serial number arithmetic: older and repeated packets are dropped.
            if (client.HasSequence && unchecked((int)(sequence - client.LastSequence)) <= 0) return;
            client.HasSequence = true;
            client.LastSequence = sequence;
            if (client.Pad is null || !_enabled) return;

            client.LastPacket = _time.GetTimestamp();
            if (report != client.Last && !TrySubmit(client, report))
            {
                failed = client;
                status = Status(client);
            }
        }

        if (failed is not null) _ = SendAsync(failed.Session, status!).AsTask();
    }

    /// <summary>
    /// Runs on a timer: neutralises a silent controller, sends waiting rumble and looks for a
    /// driver that was missing.
    /// </summary>
    public void Tick()
    {
        List<(IModuleSession Session, Envelope Status)>? updates = null;
        List<Client>? rumbling = null;
        lock (_lock)
        {
            if (!_probe.Available && _time.GetElapsedTime(_probedAt) >= ProbeInterval && Refresh().Available)
            {
                foreach (var client in _clients.Values) (updates ??= []).Add((client.Session, Status(client)));
            }

            foreach (var client in _clients.Values)
            {
                if (client.Pad is null) continue;
                if (client.Last != default && _time.GetElapsedTime(client.LastPacket) >= SilenceTimeout
                    && !TrySubmit(client, default))
                {
                    (updates ??= []).Add((client.Session, Status(client)));
                    continue;
                }

                (rumbling ??= []).Add(client);
            }
        }

        if (rumbling is not null)
        {
            foreach (var client in rumbling) FlushRumble(client);
        }

        if (updates is not null)
        {
            foreach (var (session, status) in updates) _ = SendAsync(session, status).AsTask();
        }
    }

    public async ValueTask DisposeAsync()
    {
        if (_timer is not null) await _timer.DisposeAsync();
        lock (_lock)
        {
            foreach (var client in _clients.Values) Unplug(client);
            _clients.Clear();
        }
    }

    private static async ValueTask SendAsync(IModuleSession session, Envelope message)
    {
        try
        {
            await session.SendAsync(message, session.Ended);
        }
        catch (OperationCanceledException)
        {
        }
    }

    // The methods from here to FlushRumble are called with the module lock held.

    private GamepadProbe Refresh()
    {
        _probedAt = _time.GetTimestamp();
        return _probe = backend.Probe();
    }

    private void Attach(Client client)
    {
        if (!_enabled || client.Pad is not null) return;
        client.Error = null;
        if (!Refresh().Available) return;

        IVirtualGamepad pad;
        try
        {
            pad = backend.Create();
        }
        catch (GamepadBackendException exception)
        {
            client.Error = exception.Message;
            return;
        }

        lock (client.RumbleLock)
        {
            client.Live = true;
            client.Large = client.Small = client.SentLarge = client.SentSmall = 0;
            client.HasSent = false;
        }

        pad.Rumble += (large, small) =>
        {
            lock (client.RumbleLock)
            {
                client.Large = large;
                client.Small = small;
            }

            FlushRumble(client);
        };
        client.Pad = pad;
        client.Last = default;
        client.LastPacket = _time.GetTimestamp();
        TrySubmit(client, default);
    }

    /// <summary>On failure the controller is unplugged and the reason kept for the phone.</summary>
    private bool TrySubmit(Client client, in GamepadReport report)
    {
        try
        {
            client.Pad!.Submit(report);
            client.Last = report;
            return true;
        }
        catch (Exception exception)
        {
            Unplug(client);
            client.Error = $"The virtual controller stopped responding ({exception.GetType().Name})";
            return false;
        }
    }

    private void Unplug(Client client)
    {
        lock (client.RumbleLock) client.Live = false;
        var pad = client.Pad;
        if (pad is null) return;
        client.Pad = null;
        client.Last = default;
        try
        {
            pad.Submit(default);
        }
        catch (Exception)
        {
            // Unplugging below still clears it.
        }

        try
        {
            pad.Dispose();
        }
        catch (Exception)
        {
            // The driver removes the controller when the process exits.
        }
    }

    private Envelope Status(Client client)
    {
        var (state, reason) = !_enabled
            ? (GamepadDriverState.Disabled, "Gamepad input is switched off on the PC")
            : client.Pad is not null ? (GamepadDriverState.Attached, "")
            : !_probe.Available ? (GamepadDriverState.DriverMissing, _probe.Reason ?? "")
            : client.Error is { } error ? (GamepadDriverState.Error, error)
            : (GamepadDriverState.Ready, "");
        return new Envelope
        {
            Gamepad = new GamepadMessage
            {
                Status = new GamepadStatus
                {
                    State = state,
                    Enabled = _enabled,
                    Capabilities = _probe.Available ? (uint)Capabilities : 0,
                    Reason = reason,
                },
            },
        };
    }

    /// <summary>
    /// Sends the latest motor values if they changed and the interval has passed. One send is
    /// in flight at a time, so a stop can never overtake an earlier start.
    /// </summary>
    private void FlushRumble(Client client)
    {
        byte large;
        byte small;
        lock (client.RumbleLock)
        {
            if (!client.Live || client.Sending) return;
            if (client.Large == client.SentLarge && client.Small == client.SentSmall) return;
            if (client.HasSent && _time.GetElapsedTime(client.SentAt) < RumbleInterval) return;
            large = client.SentLarge = client.Large;
            small = client.SentSmall = client.Small;
            client.SentAt = _time.GetTimestamp();
            client.HasSent = true;
            client.Sending = true;
        }

        _ = SendRumbleAsync(client, large, small);
    }

    private async Task SendRumbleAsync(Client client, byte large, byte small)
    {
        try
        {
            await SendAsync(client.Session, new Envelope
            {
                Gamepad = new GamepadMessage
                {
                    Rumble = new GamepadRumble { LargeMotor = large, SmallMotor = small },
                },
            });
        }
        finally
        {
            lock (client.RumbleLock) client.Sending = false;
        }
    }
}
