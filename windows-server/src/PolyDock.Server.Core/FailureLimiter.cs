namespace PolyDock.Server;

/// <summary>Blocks an address after too many failed attempts inside a sliding window. Thread safe.</summary>
public sealed class FailureLimiter(int maxFailures = 8, TimeSpan? window = null, TimeProvider? time = null)
{
    private const int MaxTrackedKeys = 1024;

    private readonly TimeSpan _window = window ?? TimeSpan.FromMinutes(1);
    private readonly TimeProvider _time = time ?? TimeProvider.System;
    private readonly Dictionary<string, Queue<DateTimeOffset>> _failures = new(StringComparer.Ordinal);
    private readonly Lock _lock = new();

    public bool IsBlocked(string key)
    {
        lock (_lock) return Recent(key) >= maxFailures;
    }

    public void RecordFailure(string key)
    {
        lock (_lock)
        {
            Recent(key);
            if (!_failures.TryGetValue(key, out var queue))
            {
                if (_failures.Count >= MaxTrackedKeys) _failures.Clear();
                _failures[key] = queue = new Queue<DateTimeOffset>();
            }

            queue.Enqueue(_time.GetUtcNow());
        }
    }

    private int Recent(string key)
    {
        if (!_failures.TryGetValue(key, out var queue)) return 0;
        var cutoff = _time.GetUtcNow() - _window;
        while (queue.TryPeek(out var oldest) && oldest < cutoff) queue.Dequeue();
        if (queue.Count == 0) _failures.Remove(key);
        return queue.Count;
    }
}
