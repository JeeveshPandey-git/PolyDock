namespace PolyDock.Server;

public sealed record PairedDevice(string DeviceId, string Name, DateTimeOffset PairedAt, DateTimeOffset? LastSeen);

/// <summary>Paired phones and their pairing keys, kept on disk. Thread safe.</summary>
public sealed class PairedDeviceStore
{
    private const string FileName = "devices.json";

    private readonly string _path;
    private readonly ISecretProtector _protector;
    private readonly TimeProvider _time;
    private readonly Lock _lock = new();
    private readonly Dictionary<string, Stored> _devices;

    private sealed record Stored(string DeviceId, string Name, byte[] ProtectedKey, DateTimeOffset PairedAt, DateTimeOffset? LastSeen);

    /// <exception cref="InvalidDataException">The file is damaged.</exception>
    public PairedDeviceStore(string directory, ISecretProtector protector, TimeProvider? time = null)
    {
        _path = Path.Combine(directory, FileName);
        _protector = protector;
        _time = time ?? TimeProvider.System;
        _devices = (JsonFile.Read<List<Stored>>(_path) ?? []).ToDictionary(d => d.DeviceId, StringComparer.Ordinal);
    }

    /// <summary>The list changed. Raised on whichever thread made the change.</summary>
    public event Action? Changed;

    /// <summary>A device was removed or paired again: its live sessions must end.</summary>
    public event Action<string>? KeyRevoked;

    public IReadOnlyList<PairedDevice> List()
    {
        lock (_lock)
        {
            return [.. _devices.Values
                .OrderBy(d => d.PairedAt)
                .Select(d => new PairedDevice(d.DeviceId, d.Name, d.PairedAt, d.LastSeen))];
        }
    }

    public bool TryGetKey(string deviceId, out byte[] pairingKey)
    {
        Stored? stored;
        lock (_lock) _devices.TryGetValue(deviceId, out stored);
        // Copies in and out: callers wipe their key buffers when they are done.
        pairingKey = stored is null ? [] : [.. _protector.Unprotect(stored.ProtectedKey)];
        return stored is not null;
    }

    public void Add(string deviceId, string name, byte[] pairingKey)
    {
        bool replaced;
        lock (_lock)
        {
            replaced = _devices.ContainsKey(deviceId);
            _devices[deviceId] = new Stored(deviceId, name, _protector.Protect([.. pairingKey]), _time.GetUtcNow(), null);
            Save();
        }

        if (replaced) KeyRevoked?.Invoke(deviceId);
        Changed?.Invoke();
    }

    public bool Remove(string deviceId)
    {
        lock (_lock)
        {
            if (!_devices.Remove(deviceId)) return false;
            Save();
        }

        KeyRevoked?.Invoke(deviceId);
        Changed?.Invoke();
        return true;
    }

    public void Touch(string deviceId)
    {
        lock (_lock)
        {
            if (!_devices.TryGetValue(deviceId, out var stored)) return;
            _devices[deviceId] = stored with { LastSeen = _time.GetUtcNow() };
            Save();
        }

        Changed?.Invoke();
    }

    private void Save() => JsonFile.Write(_path, _devices.Values.ToList());
}
