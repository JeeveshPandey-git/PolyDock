namespace PolyDock.Server.Protocol;

/// <summary>Sliding window over the last 1024 sequence numbers of one stream.</summary>
public sealed class ReplayWindow
{
    public const int Size = 1024;

    private readonly ulong[] _seen = new ulong[Size / 64];
    private uint _highest;
    private bool _started;

    /// <summary>True the first time a sequence number inside the window is offered.</summary>
    public bool TryAccept(uint sequence)
    {
        if (!_started || sequence > _highest)
        {
            var advance = _started ? sequence - _highest : Size;
            if (advance >= Size)
            {
                Array.Clear(_seen);
            }
            else
            {
                // Free the slots that now belong to newer sequence numbers.
                for (uint step = 1; step <= advance; step++) Clear(_highest + step);
            }

            _started = true;
            _highest = sequence;
            Mark(sequence);
            return true;
        }

        if (_highest - sequence >= Size || IsMarked(sequence)) return false;

        Mark(sequence);
        return true;
    }

    private bool IsMarked(uint sequence) => (_seen[sequence % Size / 64] & (1UL << (int)(sequence % 64))) != 0;

    private void Mark(uint sequence) => _seen[sequence % Size / 64] |= 1UL << (int)(sequence % 64);

    private void Clear(uint sequence) => _seen[sequence % Size / 64] &= ~(1UL << (int)(sequence % 64));
}
