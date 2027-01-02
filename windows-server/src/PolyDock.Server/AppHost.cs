using System.IO;
using System.Net.Sockets;
using PolyDock.Server.Modules;
using PolyDock.Server.Modules.Gamepad;
using PolyDock.Server.Modules.Input;
using PolyDock.Server.Modules.Sync;
using PolyDock.Server.Transport;

namespace PolyDock.Server;

/// <summary>Owns every long-lived service. No UI types, so view models can be built on it.</summary>
public sealed class AppHost : IAsyncDisposable
{
    private static readonly TimeSpan UsbPollInterval = TimeSpan.FromSeconds(3);

    private readonly SettingsStore _settingsStore;
    private readonly ServerIdentity _identity;
    private readonly AdbReverse _adb;
    private readonly InputModule _input;
    private readonly GamepadModule _gamepad;
    private DnsSdAdvertiser? _advertiser;
    private CancellationTokenSource? _usbStop;
    private Task _usbTask = Task.CompletedTask;

    public AppHost(string dataDirectory, ISecretProtector protector, IClipboard clipboard)
    {
        DataDirectory = dataDirectory;
        Log = new FileLog(Path.Combine(dataDirectory, "polydock.log"));
        _settingsStore = new SettingsStore(dataDirectory);
        Settings = _settingsStore.Load();
        Devices = new PairedDeviceStore(dataDirectory, protector);
        _identity = ServerIdentity.LoadOrCreate(dataDirectory, protector);
        Modules = new ModuleHost(Log);
        Modules.Register(new DiagnosticModule());
        _input = new InputModule(new SendInputInjector(), Settings.InputEnabled);
        Modules.Register(_input);
        _gamepad = new GamepadModule(new ViGEmBackend(), Settings.GamepadEnabled);
        Modules.Register(_gamepad);
        Sync = new SyncModule(
            clipboard, ReceiveFolder, Settings.ClipboardSyncEnabled, Settings.FileTransferEnabled);
        Modules.Register(Sync);
        Server = new PolyDockServer(
            new ServerOptions { TcpPort = Settings.TcpPort, UdpPort = Settings.UdpPort },
            _identity, Devices, Pairing, Sessions, Log, Modules);
        _adb = new AdbReverse(AdbReverse.FindAdb, new ProcessRunner(), Settings.TcpPort);
    }

    public string DataDirectory { get; }

    public ILog Log { get; }

    public ServerSettings Settings { get; private set; }

    public PairedDeviceStore Devices { get; }

    public PairingCoordinator Pairing { get; } = new();

    public SessionRegistry Sessions { get; } = new();

    public PolyDockServer Server { get; }

    /// <summary>Feature modules are registered here.</summary>
    public ModuleHost Modules { get; }

    public SyncModule Sync { get; }

    public string ReceiveFolder => string.IsNullOrWhiteSpace(Settings.ReceiveFolder)
        ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads", "PolyDock")
        : Settings.ReceiveFolder;

    public bool IsRunning { get; private set; }

    public string ServerStatus { get; private set; } = "Starting";

    /// <summary>Raised on a background thread.</summary>
    public event Action<string>? DiscoveryStatusChanged;

    /// <summary>Raised on a background thread.</summary>
    public event Action<UsbStatus>? UsbStatusChanged;

    public void Start()
    {
        try
        {
            Server.Start();
            IsRunning = true;
            ServerStatus = "Ready for phones";
        }
        catch (SocketException exception)
        {
            ServerStatus = $"Not running: port {Settings.TcpPort} or {Settings.UdpPort} is unavailable ({exception.SocketErrorCode}).";
            Log.Warn(ServerStatus);
            return;
        }

        // Checks for the driver now, so the window can say if it is missing.
        _ = Modules.InitializeAsync().AsTask();
        _ = AdvertiseAsync();
        if (Settings.UsbModeEnabled) ApplyUsbMode();
    }

    private async Task AdvertiseAsync()
    {
        if (!OperatingSystem.IsWindows()) return;
        try
        {
            _advertiser = new DnsSdAdvertiser();
            var registered = await _advertiser.RegisterAsync(
                _identity.ServerId, AppVersion.ProtocolVersion, AppVersion.VersionName,
                Server.TcpPort, Server.UdpPort);
            Publish(registered
                ? "Visible to phones on this network"
                : "Not discoverable. Pair with the QR code or type the address.");
        }
        catch (Exception exception) when (exception is DllNotFoundException or EntryPointNotFoundException
            or System.Runtime.InteropServices.ExternalException or OverflowException)
        {
            Publish("Not discoverable. Pair with the QR code or type the address.");
            Log.Warn($"Discovery failed: {exception.Message}");
        }

        void Publish(string status) => DiscoveryStatusChanged?.Invoke(status);
    }

    public IReadOnlyList<System.Net.IPAddress> LanAddresses() => LocalAddresses.Lan();

    /// <summary>The text for the pairing QR code.</summary>
    public string PairingText(PairingOffer offer) => new Protocol.PairingUri(
        AppVersion.ProtocolVersion, _identity.ServerId, LanAddresses(), Server.TcpPort,
        _identity.Fingerprint, offer.QrSecret).ToString();

    public void SetUsbMode(bool enabled)
    {
        if (enabled == Settings.UsbModeEnabled) return;
        Save(Settings with { UsbModeEnabled = enabled });
        if (IsRunning) ApplyUsbMode();
    }

    public void SetKeepRunningInTray(bool keep) => Save(Settings with { KeepRunningInTray = keep });

    public void SetInputEnabled(bool enabled)
    {
        if (enabled == Settings.InputEnabled) return;
        Save(Settings with { InputEnabled = enabled });
        // Releasing held input happens before this returns; telling the phones follows.
        _ = _input.SetEnabledAsync(enabled).AsTask();
    }

    public void SetGamepadEnabled(bool enabled)
    {
        if (enabled == Settings.GamepadEnabled) return;
        Save(Settings with { GamepadEnabled = enabled });
        // Controllers are unplugged before this returns; telling the phones follows.
        _ = _gamepad.SetEnabledAsync(enabled).AsTask();
    }

    public string GamepadStatus
    {
        get
        {
            if (!Settings.GamepadEnabled) return "Input disabled: no virtual controller is plugged in";
            if (Modules.Availability(GamepadModule.ModuleId) is { CanRun: false, Reason: var failure }
                && IsRunning && Sessions.Snapshot().Count > 0)
            {
                return $"Unavailable: {failure}";
            }

            var driver = _gamepad.Driver;
            // The reason is null until the driver has been checked.
            if (!driver.Available && driver.Reason is not null)
            {
                return $"{driver.Reason}. Install ViGEmBus to use a phone as a gamepad.";
            }

            var count = _gamepad.AttachedCount;
            if (count > 0) return $"Connected: {count} virtual Xbox 360 controller{(count == 1 ? "" : "s")}";
            return driver.Available ? "Ready" : "Waiting for a phone";
        }
    }

    public void SetSyncEnabled(bool clipboard, bool files)
    {
        Save(Settings with { ClipboardSyncEnabled = clipboard, FileTransferEnabled = files });
        _ = Sync.SetEnabledAsync(clipboard, files);
    }

    public void SetReceiveFolder(string folder)
    {
        Save(Settings with { ReceiveFolder = folder });
        Sync.ReceiveFolder = ReceiveFolder;
    }

    /// <summary>For the status line. A module disabled after an error stays unavailable.</summary>
    public string InputStatus => Modules.Availability(InputModule.ModuleId) is { CanRun: false, Reason: var reason }
        && IsRunning && Sessions.Snapshot().Count > 0
            ? $"Unavailable: {reason}"
            : Settings.InputEnabled ? "Ready: phones can control this PC" : "Off: phone input is ignored";

    private void Save(ServerSettings settings)
    {
        Settings = settings;
        try
        {
            _settingsStore.Save(settings);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            Log.Warn($"Settings were not saved: {exception.Message}");
        }
    }

    // Called on one thread. Each change waits for the previous loop to finish.
    private void ApplyUsbMode()
    {
        _usbStop?.Cancel();
        var previous = _usbTask;
        if (Settings.UsbModeEnabled)
        {
            var stop = _usbStop = new CancellationTokenSource();
            _usbTask = Task.Run(() => PollUsbAsync(previous, stop.Token));
        }
        else
        {
            _usbTask = Task.Run(async () =>
            {
                await previous;
                await _adb.RemoveAsync();
                UsbStatusChanged?.Invoke(new UsbStatus(UsbState.Disabled, "USB mode is off"));
            });
        }
    }

    private async Task PollUsbAsync(Task previous, CancellationToken stop)
    {
        try
        {
            await previous;
            while (!stop.IsCancellationRequested)
            {
                var status = await _adb.RefreshAsync(stop);
                if (!stop.IsCancellationRequested) UsbStatusChanged?.Invoke(status);
                await Task.Delay(UsbPollInterval, stop);
            }
        }
        catch (OperationCanceledException)
        {
        }
    }

    public async ValueTask DisposeAsync()
    {
        _usbStop?.Cancel();
        await _usbTask;
        await _adb.RemoveAsync();
        if (_advertiser is not null && OperatingSystem.IsWindows()) await _advertiser.DisposeAsync();
        await Server.DisposeAsync();
        await Modules.DisposeAsync();
        _identity.Dispose();
    }
}
