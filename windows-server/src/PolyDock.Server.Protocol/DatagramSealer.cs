using System.Security.Cryptography;

namespace PolyDock.Server.Protocol;

/// <summary>
/// Encrypts outgoing datagrams for one direction of one session. It owns the sequence
/// numbers, so create exactly one per key and keep it for the whole session: a second
/// instance would restart at zero and reuse GCM nonces. Thread safe.
/// </summary>
public sealed class DatagramSealer : IDisposable
{
    /// <summary>PROTOCOL.md: open a new session before any sequence reaches this.</summary>
    public const uint SequenceLimit = 0xFFFF0000;

    private readonly AesGcm _aes;
    private readonly byte _protocolVersion;
    private readonly uint _sessionId;
    private readonly uint _firstSequence;
    private readonly Dictionary<int, uint> _next = [];
    private readonly Lock _lock = new();

    public DatagramSealer(ReadOnlySpan<byte> key, byte protocolVersion, uint sessionId)
        : this(key, protocolVersion, sessionId, firstSequence: 0)
    {
    }

    internal DatagramSealer(ReadOnlySpan<byte> key, byte protocolVersion, uint sessionId, uint firstSequence)
    {
        _aes = new AesGcm(key, DatagramHeader.TagSize);
        _protocolVersion = protocolVersion;
        _sessionId = sessionId;
        _firstSequence = firstSequence;
    }

    /// <summary>Writes one datagram into <paramref name="destination"/> and returns its length.</summary>
    public int Seal(
        StreamType streamType,
        byte streamId,
        DatagramFlags flags,
        ulong timestampMicros,
        ReadOnlySpan<byte> payload,
        Span<byte> destination,
        ushort fragmentIndex = 0,
        ushort fragmentCount = 1)
    {
        if (payload.Length > DatagramHeader.MaxPayloadSize)
        {
            throw new ArgumentException($"Payload exceeds {DatagramHeader.MaxPayloadSize} bytes.", nameof(payload));
        }

        if (destination.Length < DatagramHeader.Size + payload.Length + DatagramHeader.TagSize)
        {
            throw new ArgumentException("Destination is too small.", nameof(destination));
        }

        if (fragmentIndex >= fragmentCount)
        {
            throw new ArgumentOutOfRangeException(nameof(fragmentIndex));
        }

        lock (_lock)
        {
            var stream = ((int)streamType << 8) | streamId;
            if (!_next.TryGetValue(stream, out var sequence)) sequence = _firstSequence;
            if (sequence >= SequenceLimit)
            {
                throw new InvalidOperationException("Sequence numbers are used up. Open a new session.");
            }

            _next[stream] = sequence + 1;

            var header = new DatagramHeader(
                _protocolVersion, streamType, flags, streamId, (ushort)payload.Length,
                _sessionId, sequence, timestampMicros, fragmentIndex, fragmentCount);
            return DatagramCrypto.Seal(_aes, header, payload, destination);
        }
    }

    public void Dispose() => _aes.Dispose();
}
