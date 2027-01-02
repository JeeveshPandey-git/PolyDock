namespace PolyDock.Server;

public sealed record ServerSettings
{
    public const int DefaultTcpPort = 47810;
    public const int DefaultUdpPort = 47811;

    public int TcpPort { get; init; } = DefaultTcpPort;

    public int UdpPort { get; init; } = DefaultUdpPort;

    public bool UsbModeEnabled { get; init; }

    public bool KeepRunningInTray { get; init; } = true;

    /// <summary>The safety toggle for touchpad, keyboard and presentation control.</summary>
    public bool InputEnabled { get; init; } = true;

    /// <summary>The safety toggle for the virtual gamepad.</summary>
    public bool GamepadEnabled { get; init; } = true;

    public bool ClipboardSyncEnabled { get; init; } = true;

    public bool FileTransferEnabled { get; init; } = true;

    /// <summary>Where received files go. Null means Downloads\PolyDock in the user profile.</summary>
    public string? ReceiveFolder { get; init; }
}

public sealed class SettingsStore(string directory)
{
    private readonly string _path = Path.Combine(directory, "settings.json");

    /// <summary>A damaged settings file falls back to the defaults: nothing in it is precious.</summary>
    public ServerSettings Load()
    {
        ServerSettings settings;
        try
        {
            settings = JsonFile.Read<ServerSettings>(_path) ?? new ServerSettings();
        }
        catch (InvalidDataException)
        {
            return new ServerSettings();
        }

        return settings with
        {
            TcpPort = settings.TcpPort is > 0 and <= 65535 ? settings.TcpPort : ServerSettings.DefaultTcpPort,
            UdpPort = settings.UdpPort is > 0 and <= 65535 ? settings.UdpPort : ServerSettings.DefaultUdpPort,
        };
    }

    public void Save(ServerSettings settings) => JsonFile.Write(_path, settings);
}
