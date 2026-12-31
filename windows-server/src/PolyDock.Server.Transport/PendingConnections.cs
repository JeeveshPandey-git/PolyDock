using System.Net;

namespace PolyDock.Server.Transport;

/// <summary>
/// Counts connections that have not authenticated, in total and per address, so one
/// machine cannot take every slot and lock the phone out. Thread safe.
/// </summary>
internal sealed class PendingConnections(int maxTotal, int maxPerAddress)
{
    private readonly Dictionary<IPAddress, int> _perAddress = [];
    private readonly Lock _lock = new();
    private int _total;

    public bool TryAcquire(IPAddress address)
    {
        lock (_lock)
        {
            var current = _perAddress.GetValueOrDefault(address);
            if (_total >= maxTotal || current >= maxPerAddress) return false;
            _perAddress[address] = current + 1;
            _total++;
            return true;
        }
    }

    public void Release(IPAddress address)
    {
        lock (_lock)
        {
            if (!_perAddress.TryGetValue(address, out var current)) return;
            if (current <= 1) _perAddress.Remove(address);
            else _perAddress[address] = current - 1;
            _total--;
        }
    }
}
