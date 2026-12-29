namespace PolyDock.Server.Tests;

internal sealed class TempFolder : IDisposable
{
    public string Path { get; } = Directory.CreateTempSubdirectory("polydock-test-").FullName;

    public void Dispose()
    {
        try
        {
            Directory.Delete(Path, recursive: true);
        }
        catch (IOException)
        {
        }
    }
}

/// <summary>Stands in for DPAPI. Reversible, but never equal to the input.</summary>
internal sealed class TestProtector : ISecretProtector
{
    public byte[] Protect(byte[] data) => Flip(data);

    public byte[] Unprotect(byte[] data) => Flip(data);

    private static byte[] Flip(byte[] data) => [.. data.Select(b => (byte)(b ^ 0x5A))];
}

internal sealed class ManualTime : TimeProvider
{
    private DateTimeOffset _now = new(2026, 1, 1, 0, 0, 0, TimeSpan.Zero);

    public override DateTimeOffset GetUtcNow() => _now;

    public void Advance(TimeSpan by) => _now += by;
}
