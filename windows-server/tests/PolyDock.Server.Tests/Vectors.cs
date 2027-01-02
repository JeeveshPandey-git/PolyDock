using System.Globalization;

namespace PolyDock.Server.Tests;

/// <summary>Reads the golden vectors in protocol/testvectors, shared with the Android tests.</summary>
internal sealed class Vectors
{
    private readonly Dictionary<string, string> _values = new(StringComparer.Ordinal);

    private Vectors(string fileName)
    {
        foreach (var line in File.ReadAllLines(Path.Combine(AppContext.BaseDirectory, "testvectors", fileName)))
        {
            if (line.Length == 0 || line[0] == '#') continue;
            var split = line.IndexOf('=');
            _values.Add(line[..split], line[(split + 1)..]);
        }
    }

    public static Vectors Datagram { get; } = new("datagram-v1.properties");

    public static Vectors Control { get; } = new("control-v1.properties");

    public static Vectors Auth { get; } = new("auth-v1.properties");

    public static Vectors Input { get; } = new("input-v1.properties");

    public static Vectors Sync { get; } = new("sync-v1.properties");

    public static Vectors Gamepad { get; } = new("gamepad-v1.properties");

    public string Text(string key) => _values[key];

    public byte[] Bytes(string key) => Convert.FromHexString(_values[key]);

    public ulong Number(string key) => ulong.Parse(_values[key], CultureInfo.InvariantCulture);

    public DatagramHeader Header(string name) => new(
        (byte)Number("protocolVersion"),
        (StreamType)Number($"{name}.streamType"),
        (DatagramFlags)Number($"{name}.flags"),
        (byte)Number($"{name}.streamId"),
        (ushort)Bytes($"{name}.payload").Length,
        (uint)Number("sessionId"),
        (uint)Number($"{name}.sequence"),
        Number($"{name}.timestampUs"),
        (ushort)Number($"{name}.fragmentIndex"),
        (ushort)Number($"{name}.fragmentCount"));
}
