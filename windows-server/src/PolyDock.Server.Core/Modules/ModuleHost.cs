using System.Collections.Concurrent;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules;

/// <summary>
/// The module registry. It runs each module's lifecycle per session, routes control
/// messages and datagrams to the module that claimed them, exchanges FeatureStatus
/// with the phone and contains module failures. Thread safe.
/// </summary>
public sealed class ModuleHost(ILog? log = null) : IAsyncDisposable
{
    private sealed class Entry(IFeatureModule module)
    {
        public IFeatureModule Module { get; } = module;

        public string Id { get; } = module.Id;

        public volatile FeatureAvailability Availability = FeatureAvailability.Unavailable("Not initialised.");
    }

    private sealed class SessionState(IModuleSession session)
    {
        public IModuleSession Session { get; } = session;

        /// <summary>Guards Started and Peer, and is held while a datagram is handled.</summary>
        public Lock Gate { get; } = new();

        public HashSet<Entry> Started { get; } = [];

        public Dictionary<string, FeatureAvailability> Peer { get; } = new(StringComparer.Ordinal);
    }

    private readonly ILog _log = log ?? NullLog.Instance;
    private readonly List<Entry> _modules = [];
    private readonly Dictionary<Envelope.BodyOneofCase, Entry> _byMessage = [];
    private readonly Entry?[] _byStream = new Entry?[256];
    private readonly ConcurrentDictionary<uint, SessionState> _sessions = new();
    private readonly SemaphoreSlim _initialising = new(1, 1);
    private bool _initialised;

    /// <summary>Register every module before the first session.</summary>
    /// <exception cref="ArgumentException">An ID, message or stream is already taken or reserved.</exception>
    public void Register(IFeatureModule module)
    {
        if (_initialised) throw new InvalidOperationException("Modules are already initialised.");
        if (_modules.Any(e => e.Id == module.Id))
        {
            throw new ArgumentException($"Module '{module.Id}' is already registered.", nameof(module));
        }

        foreach (var message in module.ControlMessages)
        {
            if (IsReserved(message) || _byMessage.ContainsKey(message))
            {
                throw new ArgumentException($"Control message {message} is not available.", nameof(module));
            }
        }

        foreach (var stream in module.Streams)
        {
            if (stream == StreamType.Keepalive || _byStream[(byte)stream] is not null)
            {
                throw new ArgumentException($"Stream {stream} is not available.", nameof(module));
            }
        }

        if (module is IBulkModule && _modules.Any(e => e.Module is IBulkModule))
        {
            throw new ArgumentException("Another module already takes BULK connections.", nameof(module));
        }

        var entry = new Entry(module);
        _modules.Add(entry);
        foreach (var message in module.ControlMessages) _byMessage[message] = entry;
        foreach (var stream in module.Streams) _byStream[(byte)stream] = entry;
    }

    /// <summary>Safe to call more than once. A module that throws is left unavailable.</summary>
    public async ValueTask InitializeAsync(CancellationToken cancellationToken = default)
    {
        await _initialising.WaitAsync(cancellationToken);
        try
        {
            if (_initialised) return;
            var context = new ModuleContext(_log);
            foreach (var entry in _modules)
            {
                try
                {
                    entry.Availability = await entry.Module.InitAsync(context, cancellationToken);
                }
                catch (Exception exception) when (exception is not OperationCanceledException)
                {
                    Report(entry, "initialise", exception);
                    entry.Availability = FeatureAvailability.Unavailable("The module could not start.");
                }
            }

            _initialised = true;
        }
        finally
        {
            _initialising.Release();
        }
    }

    public FeatureAvailability? Availability(string featureId) =>
        _modules.FirstOrDefault(e => e.Id == featureId)?.Availability;

    /// <summary>What the phone reported for a feature, or null if it has not said.</summary>
    public FeatureAvailability? PeerAvailability(uint sessionId, string featureId)
    {
        if (!_sessions.TryGetValue(sessionId, out var state)) return null;
        lock (state.Gate) return state.Peer.GetValueOrDefault(featureId);
    }

    /// <summary>Starts the available modules for a new session, then tells the phone what is available.</summary>
    public async ValueTask OpenAsync(IModuleSession session, CancellationToken cancellationToken = default)
    {
        await InitializeAsync(cancellationToken);
        var state = new SessionState(session);
        _sessions[session.Id] = state;

        foreach (var entry in _modules)
        {
            if (!entry.Availability.CanRun) continue;
            try
            {
                await entry.Module.StartAsync(session, cancellationToken);
                lock (state.Gate) state.Started.Add(entry);
            }
            catch (Exception exception) when (exception is not OperationCanceledException)
            {
                Report(entry, "start", exception);
                await DisableAsync(entry);
            }
        }

        foreach (var entry in _modules)
        {
            await session.SendAsync(Status(entry), cancellationToken);
        }
    }

    /// <summary>False when no running module takes the message, so the transport can say so.</summary>
    public async ValueTask<bool> DispatchControlAsync(
        IModuleSession session, Envelope message, CancellationToken cancellationToken = default)
    {
        if (!_sessions.TryGetValue(session.Id, out var state)) return false;

        if (message.BodyCase == Envelope.BodyOneofCase.FeatureStatus)
        {
            await ReceiveStatusAsync(state, message.FeatureStatus);
            return true;
        }

        Entry? entry;
        if (message.BodyCase == Envelope.BodyOneofCase.Stream)
        {
            var type = message.Stream.StreamType;
            entry = type < _byStream.Length ? _byStream[type] : null;
        }
        else
        {
            entry = _byMessage.GetValueOrDefault(message.BodyCase);
        }

        if (entry is null || !IsStarted(state, entry)) return false;
        try
        {
            await entry.Module.OnControlAsync(session, message, cancellationToken);
            return true;
        }
        catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
        {
            Report(entry, "handle a message", exception);
            await DisableAsync(entry);
            return false;
        }
    }

    /// <summary>Called from the receive loops. Allocates nothing unless a module fails.</summary>
    public bool DispatchDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload)
    {
        var entry = _byStream[(byte)header.StreamType];
        if (entry is null || !_sessions.TryGetValue(session.Id, out var state)) return false;

        Exception failure;
        // Held during the call, so StopAsync never overtakes a datagram being applied.
        lock (state.Gate)
        {
            if (!state.Started.Contains(entry)) return false;
            try
            {
                entry.Module.OnDatagram(session, header, payload);
                return true;
            }
            catch (Exception exception)
            {
                failure = exception;
            }
        }

        Report(entry, "handle a datagram", failure);
        _ = DisableAsync(entry).AsTask();
        return false;
    }

    /// <summary>
    /// Gives a BULK connection to the running module that takes them. False when there is none.
    /// A failed transfer does not disable the module.
    /// </summary>
    public async ValueTask<bool> HandleBulkAsync(
        IModuleSession session, Stream stream, CancellationToken cancellationToken)
    {
        var entry = _modules.FirstOrDefault(e => e.Module is IBulkModule);
        if (entry is null || !_sessions.TryGetValue(session.Id, out var state) || !IsStarted(state, entry))
        {
            return false;
        }

        try
        {
            await ((IBulkModule)entry.Module).HandleBulkAsync(session, stream, cancellationToken);
        }
        catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
        {
            Report(entry, "handle a transfer", exception);
        }

        return true;
    }

    /// <summary>Stops the modules of a session that ended. Safe to call twice.</summary>
    public async ValueTask CloseAsync(IModuleSession session)
    {
        if (!_sessions.TryRemove(session.Id, out var state)) return;
        for (var i = _modules.Count - 1; i >= 0; i--)
        {
            await StopIfStartedAsync(state, _modules[i]);
        }
    }

    public async ValueTask DisposeAsync()
    {
        foreach (var state in _sessions.Values.ToList()) await CloseAsync(state.Session);
        foreach (var entry in _modules)
        {
            try
            {
                await entry.Module.DisposeAsync();
            }
            catch (Exception exception)
            {
                Report(entry, "dispose", exception);
            }
        }
    }

    private static bool IsReserved(Envelope.BodyOneofCase message) => message is
        Envelope.BodyOneofCase.None or Envelope.BodyOneofCase.Hello or Envelope.BodyOneofCase.Challenge
        or Envelope.BodyOneofCase.Auth or Envelope.BodyOneofCase.AuthOk or Envelope.BodyOneofCase.VersionMismatch
        or Envelope.BodyOneofCase.Pairing or Envelope.BodyOneofCase.Ping or Envelope.BodyOneofCase.Pong
        or Envelope.BodyOneofCase.Error or Envelope.BodyOneofCase.FeatureStatus or Envelope.BodyOneofCase.Stream;

    private static Envelope Status(Entry entry)
    {
        var availability = entry.Availability;
        return new Envelope
        {
            FeatureStatus = new FeatureStatus
            {
                FeatureId = entry.Id,
                State = availability.State,
                Reason = availability.Reason ?? "",
                SetupGuideId = availability.SetupGuideId ?? "",
            },
        };
    }

    private async ValueTask ReceiveStatusAsync(SessionState state, FeatureStatus status)
    {
        // Only features this PC knows are kept, so a phone cannot grow the dictionary.
        var entry = _modules.FirstOrDefault(e => e.Id == status.FeatureId);
        if (entry is null) return;

        var availability = new FeatureAvailability(status.State, status.Reason, status.SetupGuideId);
        lock (state.Gate) state.Peer[entry.Id] = availability;
        if (!IsStarted(state, entry)) return;
        try
        {
            entry.Module.OnPeerStatus(state.Session, availability);
        }
        catch (Exception exception)
        {
            Report(entry, "handle the phone's status", exception);
            await DisableAsync(entry);
        }
    }

    private static bool IsStarted(SessionState state, Entry entry)
    {
        lock (state.Gate) return state.Started.Contains(entry);
    }

    private async ValueTask StopIfStartedAsync(SessionState state, Entry entry)
    {
        lock (state.Gate)
        {
            if (!state.Started.Remove(entry)) return;
        }

        try
        {
            await entry.Module.StopAsync(state.Session, CancellationToken.None);
        }
        catch (Exception exception)
        {
            Report(entry, "stop", exception);
        }
    }

    /// <summary>Marks a failed module unavailable, stops it everywhere and tells the phones.</summary>
    private async ValueTask DisableAsync(Entry entry)
    {
        entry.Availability = FeatureAvailability.Unavailable("The module stopped after an error.");
        foreach (var state in _sessions.Values.ToList())
        {
            var wasStarted = IsStarted(state, entry);
            await StopIfStartedAsync(state, entry);
            if (!wasStarted) continue;
            try
            {
                await state.Session.SendAsync(Status(entry), state.Session.Ended);
            }
            catch (OperationCanceledException)
            {
            }
        }
    }

    // The type only: an exception message could quote what the user typed or copied.
    private void Report(Entry entry, string action, Exception exception) =>
        _log.Warn($"Module '{entry.Id}' failed to {action}: {exception.GetType().Name}.");
}
