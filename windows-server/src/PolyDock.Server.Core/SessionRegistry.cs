using System.Security.Cryptography;

namespace PolyDock.Server;

/// <summary>The live sessions, at most one per phone. Thread safe.</summary>
public sealed class SessionRegistry
{
    private readonly Dictionary<uint, Session> _sessions = [];
    private readonly Lock _lock = new();

    public event Action? Changed;

    public uint NewId()
    {
        Span<byte> bytes = stackalloc byte[4];
        lock (_lock)
        {
            while (true)
            {
                RandomNumberGenerator.Fill(bytes);
                var id = BitConverter.ToUInt32(bytes);
                if (id != 0 && !_sessions.ContainsKey(id)) return id;
            }
        }
    }

    /// <summary>A phone that reconnects replaces its old session.</summary>
    public void Add(Session session)
    {
        lock (_lock)
        {
            foreach (var old in _sessions.Values.Where(s => s.DeviceId == session.DeviceId).ToList())
            {
                _sessions.Remove(old.Id);
                old.End();
            }

            _sessions.Add(session.Id, session);
        }

        Changed?.Invoke();
    }

    public bool TryGet(uint id, out Session? session)
    {
        lock (_lock) return _sessions.TryGetValue(id, out session);
    }

    public IReadOnlyList<Session> Snapshot()
    {
        lock (_lock) return [.. _sessions.Values.OrderBy(s => s.ConnectedAt)];
    }

    public void Remove(Session session)
    {
        bool removed;
        lock (_lock)
        {
            removed = _sessions.TryGetValue(session.Id, out var current)
                && ReferenceEquals(current, session)
                && _sessions.Remove(session.Id);
        }

        session.Dispose();
        if (removed) Changed?.Invoke();
    }

    public void EndForDevice(string deviceId)
    {
        foreach (var session in Snapshot().Where(s => s.DeviceId == deviceId)) session.End();
    }

    public void EndAll()
    {
        foreach (var session in Snapshot()) session.End();
    }
}
