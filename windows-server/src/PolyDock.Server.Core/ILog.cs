using System.Globalization;

namespace PolyDock.Server;

/// <summary>Never pass keys, PINs, clipboard text, keystrokes or notification text to a log.</summary>
public interface ILog
{
    void Info(string message);

    void Warn(string message);
}

public sealed class NullLog : ILog
{
    public static NullLog Instance { get; } = new();

    public void Info(string message) { }

    public void Warn(string message) { }
}

/// <summary>Appends to one text file and starts it again once it passes 1 MiB.</summary>
public sealed class FileLog(string path) : ILog
{
    private const long MaxBytes = 1024 * 1024;
    private readonly Lock _lock = new();

    public void Info(string message) => Write("INFO", message);

    public void Warn(string message) => Write("WARN", message);

    private void Write(string level, string message)
    {
        var line = string.Create(CultureInfo.InvariantCulture, $"{DateTimeOffset.Now:O} {level} {message}{Environment.NewLine}");
        lock (_lock)
        {
            try
            {
                Directory.CreateDirectory(Path.GetDirectoryName(path)!);
                if (File.Exists(path) && new FileInfo(path).Length > MaxBytes) File.Delete(path);
                File.AppendAllText(path, line);
            }
            catch (IOException)
            {
                // Logging must never take the server down.
            }
            catch (UnauthorizedAccessException)
            {
            }
        }
    }
}
