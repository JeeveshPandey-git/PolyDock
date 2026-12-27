using System.Security.Cryptography;

namespace PolyDock.Server.Protocol;

/// <summary>
/// Authenticates and decrypts incoming datagrams for one direction of one session.
/// Not thread safe: use it from the single receive loop.
/// </summary>
public sealed class DatagramOpener : IDisposable
{
    private readonly AesGcm _aes;
    private readonly byte _protocolVersion;
    private readonly uint _sessionId;
    private readonly Dictionary<int, ReplayWindow> _windows = [];

    public DatagramOpener(ReadOnlySpan<byte> key, byte protocolVersion, uint sessionId)
    {
        _aes = new AesGcm(key, DatagramHeader.TagSize);
        _protocolVersion = protocolVersion;
        _sessionId = sessionId;
    }

    /// <summary>
    /// Returns false for anything that must be dropped silently: malformed, wrong session
    /// or version, failed authentication, or replayed.
    /// </summary>
    public bool TryOpen(ReadOnlySpan<byte> datagram, Span<byte> plaintext, out DatagramHeader header)
    {
        if (!DatagramHeader.TryParse(datagram, out header)) return false;
        if (header.ProtocolVersion != _protocolVersion || header.SessionId != _sessionId) return false;

        var payload = plaintext[..header.PayloadLength];
        Span<byte> nonce = stackalloc byte[DatagramCrypto.NonceSize];
        DatagramCrypto.WriteNonce(header, nonce);
        try
        {
            _aes.Decrypt(
                nonce,
                datagram.Slice(DatagramHeader.Size, header.PayloadLength),
                datagram[^DatagramHeader.TagSize..],
                payload,
                datagram[..DatagramHeader.Size]);
        }
        catch (AuthenticationTagMismatchException)
        {
            return false;
        }

        // The window is touched only after the tag verifies, so forgeries cannot move it.
        var stream = ((int)header.StreamType << 8) | header.StreamId;
        if (!_windows.TryGetValue(stream, out var window)) _windows[stream] = window = new ReplayWindow();
        if (window.TryAccept(header.Sequence)) return true;

        payload.Clear();
        return false;
    }

    public void Dispose() => _aes.Dispose();
}
