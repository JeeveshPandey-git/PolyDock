using System.Buffers;
using System.Buffers.Binary;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;

namespace PolyDock.Server.Protocol;

/// <summary>Which way a BULK connection carries a file, seen from the phone.</summary>
public enum BulkDirection : byte
{
    Upload = 1,
    Download = 2,
}

/// <summary>
/// File framing on a BULK connection (PROTOCOL.md section 10): a 16-byte header from the
/// phone, then chunks of u32 length plus bytes, ended by a zero length.
/// </summary>
public static class BulkFraming
{
    public const int HeaderSize = 16;
    public const int MaxChunk = 64 * 1024;
    private const uint Magic = 0x50444246; // "PDBF"

    public static byte[] Header(BulkDirection direction, ulong transferId)
    {
        var header = new byte[HeaderSize];
        BinaryPrimitives.WriteUInt32BigEndian(header, Magic);
        header[4] = (byte)direction;
        BinaryPrimitives.WriteUInt64BigEndian(header.AsSpan(8), transferId);
        return header;
    }

    /// <exception cref="InvalidDataException">Not a file header.</exception>
    public static async ValueTask<(BulkDirection Direction, ulong TransferId)> ReadHeaderAsync(
        Stream stream, CancellationToken cancellationToken)
    {
        var header = new byte[HeaderSize];
        await stream.ReadExactlyAsync(header, cancellationToken);
        var direction = (BulkDirection)header[4];
        if (BinaryPrimitives.ReadUInt32BigEndian(header) != Magic
            || direction is not (BulkDirection.Upload or BulkDirection.Download)
            || header[5] != 0 || header[6] != 0 || header[7] != 0)
        {
            throw new InvalidDataException("Not a file header.");
        }

        return (direction, BinaryPrimitives.ReadUInt64BigEndian(header.AsSpan(8)));
    }

    /// <summary>Sends exactly <paramref name="size"/> bytes of <paramref name="source"/>.</summary>
    /// <exception cref="InvalidDataException">The source is shorter than it was.</exception>
    public static async Task SendAsync(
        Stream stream, Stream source, long size, Action<long> progress, TimeSpan idle,
        CancellationToken cancellationToken)
    {
        var buffer = ArrayPool<byte>.Shared.Rent(4 + MaxChunk);
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        try
        {
            long sent = 0;
            while (sent < size)
            {
                limit.CancelAfter(idle);
                var want = (int)Math.Min(MaxChunk, size - sent);
                var read = await source.ReadAsync(buffer.AsMemory(4, want), limit.Token);
                if (read == 0) throw new InvalidDataException("The file became shorter.");
                BinaryPrimitives.WriteUInt32BigEndian(buffer, (uint)read);
                await stream.WriteAsync(buffer.AsMemory(0, 4 + read), limit.Token);
                sent += read;
                progress(sent);
            }

            BinaryPrimitives.WriteUInt32BigEndian(buffer, 0);
            await stream.WriteAsync(buffer.AsMemory(0, 4), limit.Token);
            await stream.FlushAsync(limit.Token);
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }

    /// <summary>Writes the chunks to <paramref name="target"/> and returns their SHA-256.</summary>
    /// <exception cref="InvalidDataException">More or fewer bytes than offered, or a bad chunk.</exception>
    public static async Task<byte[]> ReceiveAsync(
        Stream stream, Stream target, long size, Action<long> progress, TimeSpan idle,
        CancellationToken cancellationToken)
    {
        var buffer = ArrayPool<byte>.Shared.Rent(MaxChunk);
        using var hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        try
        {
            long received = 0;
            while (true)
            {
                limit.CancelAfter(idle);
                await stream.ReadExactlyAsync(buffer.AsMemory(0, 4), limit.Token);
                var length = BinaryPrimitives.ReadUInt32BigEndian(buffer);
                if (length == 0) break;
                if (length > MaxChunk || received + length > size) throw new InvalidDataException("Bad chunk length.");
                await stream.ReadExactlyAsync(buffer.AsMemory(0, (int)length), limit.Token);
                hash.AppendData(buffer, 0, (int)length);
                await target.WriteAsync(buffer.AsMemory(0, (int)length), limit.Token);
                received += length;
                progress(received);
            }

            if (received != size) throw new InvalidDataException("The file is incomplete.");
            return hash.GetHashAndReset();
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
        }
    }
}

/// <summary>Turns a name from the other side into a safe file name (PROTOCOL.md section 10).</summary>
public static class FileNames
{
    public const int MaxLength = 150;

    private static readonly HashSet<string> Reserved = new(StringComparer.Ordinal)
    {
        "CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$",
        "COM0", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "COM¹", "COM²", "COM³",
        "LPT0", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9", "LPT¹", "LPT²", "LPT³",
    };

    public static string Sanitize(string? name)
    {
        var text = name ?? "";
        text = text[(text.LastIndexOfAny(['/', '\\']) + 1)..];

        var clean = new StringBuilder(text.Length);
        // EnumerateRunes turns an unpaired surrogate into U+FFFD, which is harmless.
        foreach (var rune in text.EnumerateRunes())
        {
            var category = Rune.GetUnicodeCategory(rune);
            if (category is UnicodeCategory.Control or UnicodeCategory.Format) continue;
            if (rune.Value is '<' or '>' or ':' or '"' or '|' or '?' or '*') clean.Append('_');
            else clean.Append(rune.ToString());
        }

        var result = clean.ToString().TrimStart(' ').TrimEnd('.', ' ');
        if (result.Length == 0) return "file";

        var stem = result.Split('.')[0].TrimEnd(' ').ToUpperInvariant();
        if (Reserved.Contains(stem)) result = "_" + result;
        if (result.Length <= MaxLength) return result;

        var dot = result.LastIndexOf('.');
        var extension = dot > 0 && result.Length - dot <= 20 ? result[dot..] : "";
        var keep = MaxLength - extension.Length;
        if (char.IsHighSurrogate(result[keep - 1])) keep--;
        var head = result[..keep];
        if (extension.Length == 0) head = head.TrimEnd('.', ' ');
        return head + extension;
    }
}

/// <summary>
/// Stops one clipboard item bouncing between the two devices: it remembers what was last
/// synced in either direction. Line endings do not count as a difference. Thread safe.
/// </summary>
public sealed class ClipboardGuard
{
    public const int MaxBytes = 256 * 1024;

    private readonly Lock _lock = new();
    private byte[] _last = [];

    public static byte[] Hash(string text) => SHA256.HashData(Encoding.UTF8.GetBytes(text));

    /// <summary>True, once, when the text differs from the last item seen.</summary>
    public bool Changed(string text)
    {
        var hash = Hash(text.Replace("\r\n", "\n"));
        lock (_lock)
        {
            if (hash.AsSpan().SequenceEqual(_last)) return false;
            _last = hash;
            return true;
        }
    }
}
