using System.Text.Json;

namespace PolyDock.Server.Tests;

public class VersionWiringTests
{
    [Fact]
    public void AppVersion_is_generated_from_version_json()
    {
        using var json = JsonDocument.Parse(File.ReadAllText(Path.Combine(AppContext.BaseDirectory, "version.json")));
        var root = json.RootElement;

        Assert.Equal(root.GetProperty("versionName").GetString(), AppVersion.VersionName);
        Assert.Equal(root.GetProperty("versionCode").GetInt32(), AppVersion.VersionCode);
        Assert.Equal(root.GetProperty("codename").GetString(), AppVersion.Codename);
        Assert.Equal(root.GetProperty("protocolVersion").GetByte(), AppVersion.ProtocolVersion);
        Assert.Equal($"PolyDock v{AppVersion.VersionName} (\"{AppVersion.Codename}\")", AppVersion.DisplayString);
    }
}
