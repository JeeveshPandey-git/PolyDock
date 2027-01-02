using System.Collections.ObjectModel;
using System.Globalization;
using System.Windows.Input;
using PolyDock.Server.Transport;

namespace PolyDock.Server.ViewModels;

public sealed record ConnectionRow(string Name, string Detail);

public sealed record DeviceRow(string DeviceId, string Name, string Detail);

/// <summary>Everything the window shows. Members are used from the UI thread only.</summary>
public sealed class MainViewModel : ObservableObject
{
    private const int PairingTab = 1;

    private readonly AppHost _host;
    private readonly Action<Action> _dispatch;
    private readonly Func<string, byte[]> _renderQr;
    private readonly Func<string, bool> _confirm;
    private PairingOffer? _shownOffer;
    private int _selectedTab;
    private string _serverStatus = "Starting";
    private string _discoveryStatus = "Checking";
    private string _usbStatus = "USB mode is off";
    private string _addresses = "";
    private string _connectionSummary = "No phone connected";
    private string? _warning;
    private string? _pairingNotice;
    private bool _isPairingOpen;
    private string _pin = "";
    private string _pinHint = "";
    private string _countdown = "";
    private byte[]? _qrPng;

    public MainViewModel(
        AppHost host, Action<Action> dispatch, Func<string, byte[]> renderQr, Func<string, bool> confirm)
    {
        _host = host;
        _dispatch = dispatch;
        _renderQr = renderQr;
        _confirm = confirm;
        Sync = new SyncViewModel(host, dispatch);

        OpenPairingCommand = new RelayCommand(_ => OpenPairing());
        ClosePairingCommand = new RelayCommand(_ => LeavePairing());
        RemoveDeviceCommand = new RelayCommand(row => RemoveDevice(row as DeviceRow));
        DismissWarningCommand = new RelayCommand(_ => Warning = null);

        host.Sessions.Changed += () => _dispatch(RefreshConnections);
        host.Devices.Changed += () => _dispatch(RefreshDevices);
        host.Pairing.Changed += () => _dispatch(RefreshPairing);
        host.DiscoveryStatusChanged += status => _dispatch(() => DiscoveryStatus = status);
        host.UsbStatusChanged += status => _dispatch(() => UsbStatus = status.Message);
        host.Server.VersionMismatch += info => _dispatch(() => Warn(info.Message));
        host.Server.DevicePaired += name => _dispatch(() => Paired(name));
    }

    public SyncViewModel Sync { get; }

    /// <summary>A title and message worth a tray balloon.</summary>
    public event Action<string, string>? Notification;

    public ObservableCollection<ConnectionRow> Connections { get; } = [];

    public ObservableCollection<DeviceRow> Devices { get; } = [];

    public ICommand OpenPairingCommand { get; }

    public ICommand ClosePairingCommand { get; }

    public ICommand RemoveDeviceCommand { get; }

    public ICommand DismissWarningCommand { get; }

    public string DisplayString => AppVersion.DisplayString;

    public string VersionName => AppVersion.VersionName;

    public string Codename => AppVersion.Codename;

    public string ProtocolVersion => AppVersion.ProtocolVersion.ToString(CultureInfo.InvariantCulture);

    public string DataDirectory => _host.DataDirectory;

    public string Ports => string.Create(
        CultureInfo.InvariantCulture, $"TCP {_host.Settings.TcpPort}, UDP {_host.Settings.UdpPort}");

    public int SelectedTab
    {
        get => _selectedTab;
        set
        {
            // Pairing is open only while its screen is showing.
            if (Set(ref _selectedTab, value) && value != PairingTab) _host.Pairing.Close();
        }
    }

    public string ServerStatus { get => _serverStatus; private set => Set(ref _serverStatus, value); }

    public string DiscoveryStatus { get => _discoveryStatus; private set => Set(ref _discoveryStatus, value); }

    public string UsbStatus { get => _usbStatus; private set => Set(ref _usbStatus, value); }

    public string Addresses { get => _addresses; private set => Set(ref _addresses, value); }

    public string ConnectionSummary { get => _connectionSummary; private set => Set(ref _connectionSummary, value); }

    public string? Warning
    {
        get => _warning;
        private set
        {
            if (Set(ref _warning, value)) Raise(nameof(HasWarning));
        }
    }

    public bool HasWarning => Warning is not null;

    public string? PairingNotice
    {
        get => _pairingNotice;
        private set
        {
            if (Set(ref _pairingNotice, value)) Raise(nameof(HasPairingNotice));
        }
    }

    public bool HasPairingNotice => PairingNotice is not null;

    public bool HasConnections => Connections.Count > 0;

    public bool HasNoConnections => Connections.Count == 0;

    public bool HasNoDevices => Devices.Count == 0;

    public bool IsPairingOpen
    {
        get => _isPairingOpen;
        private set
        {
            if (Set(ref _isPairingOpen, value)) Raise(nameof(IsPairingClosed));
        }
    }

    public bool IsPairingClosed => !IsPairingOpen;

    public string Pin { get => _pin; private set => Set(ref _pin, value); }

    public string PinHint { get => _pinHint; private set => Set(ref _pinHint, value); }

    public string Countdown { get => _countdown; private set => Set(ref _countdown, value); }

    public byte[]? QrPng { get => _qrPng; private set => Set(ref _qrPng, value); }

    public bool UsbModeEnabled
    {
        get => _host.Settings.UsbModeEnabled;
        set
        {
            _host.SetUsbMode(value);
            if (value) UsbStatus = "Looking for your phone";
            Raise();
        }
    }

    /// <summary>The safety toggle for the Input module.</summary>
    public bool InputEnabled
    {
        get => _host.Settings.InputEnabled;
        set
        {
            _host.SetInputEnabled(value);
            Raise();
            Raise(nameof(InputStatus));
        }
    }

    public string InputStatus => _host.InputStatus;

    /// <summary>The safety toggle for the virtual gamepad.</summary>
    public bool GamepadEnabled
    {
        get => _host.Settings.GamepadEnabled;
        set
        {
            _host.SetGamepadEnabled(value);
            Raise();
            Raise(nameof(GamepadStatus));
        }
    }

    public string GamepadStatus => _host.GamepadStatus;

    public bool KeepRunningInTray
    {
        get => _host.Settings.KeepRunningInTray;
        set
        {
            _host.SetKeepRunningInTray(value);
            Raise();
        }
    }

    /// <summary>Call once, after subscribing to <see cref="Notification"/>.</summary>
    public void Start()
    {
        _host.Start();
        ServerStatus = _host.ServerStatus;
        if (!_host.IsRunning)
        {
            DiscoveryStatus = "Off";
            Warn(_host.ServerStatus);
        }

        Addresses = DescribeAddresses();
        RefreshConnections();
        RefreshDevices();
        RefreshPairing();
    }

    public void ShowPairing()
    {
        SelectedTab = PairingTab;
        OpenPairing();
    }

    public void OpenPairing()
    {
        if (!_host.IsRunning) return;
        PairingNotice = null;
        Addresses = DescribeAddresses();
        _host.Pairing.Open();
        RefreshPairing();
    }

    public void LeavePairing()
    {
        _host.Pairing.Close();
        RefreshPairing();
    }

    /// <summary>Once a second: the countdown and expiry.</summary>
    public void Tick()
    {
        // A module can be disabled on a network thread; this picks it up.
        Raise(nameof(InputStatus));
        Raise(nameof(GamepadStatus));
        if (IsPairingOpen) RefreshPairing();
    }

    private void RefreshPairing()
    {
        var offer = _host.Pairing.Current;
        IsPairingOpen = offer is not null;
        if (offer is null)
        {
            _shownOffer = null;
            QrPng = null;
            Pin = "";
            return;
        }

        if (!ReferenceEquals(offer, _shownOffer))
        {
            _shownOffer = offer;
            QrPng = _renderQr(_host.PairingText(offer));
        }

        var left = _host.Pairing.PinAttemptsLeft;
        Pin = left > 0 ? $"{offer.Pin[..3]} {offer.Pin[3..]}" : "------";
        PinHint = left switch
        {
            0 => "PIN disabled after 3 tries. Scan the QR code, or get a new code.",
            PairingCoordinator.MaxPinAttempts => "Or type this PIN on your phone.",
            _ => $"Or type this PIN on your phone. Tries left: {left}.",
        };
        var seconds = Math.Max(0, (int)Math.Ceiling((offer.ExpiresAt - DateTimeOffset.UtcNow).TotalSeconds));
        Countdown = $"Expires in {seconds} s";
    }

    private void Paired(string name)
    {
        PairingNotice = $"{name} is paired.";
        Notification?.Invoke("Phone paired", PairingNotice);
    }

    private void Warn(string message)
    {
        if (Warning == message) return; // A phone that keeps retrying is announced once.
        Warning = message;
        Notification?.Invoke("PolyDock", message);
    }

    private void RemoveDevice(DeviceRow? row)
    {
        if (row is null || !_confirm($"Remove {row.Name}? It has to be paired again before it can connect.")) return;
        _host.Devices.Remove(row.DeviceId);
    }

    private void RefreshConnections()
    {
        Connections.Clear();
        foreach (var session in _host.Sessions.Snapshot())
        {
            Connections.Add(new ConnectionRow(
                session.DeviceName,
                $"{(session.ViaUsb ? "USB" : "Wi-Fi")}, PolyDock {session.PhoneVersionName}, since {session.ConnectedAt.ToLocalTime():t}"));
        }

        ConnectionSummary = Connections.Count switch
        {
            0 => "No phone connected",
            1 => "1 phone connected",
            var count => $"{count} phones connected",
        };
        Raise(nameof(HasConnections));
        Raise(nameof(HasNoConnections));
    }

    private void RefreshDevices()
    {
        Devices.Clear();
        foreach (var device in _host.Devices.List())
        {
            var seen = device.LastSeen is { } last ? $"last connected {last.ToLocalTime():g}" : "not connected yet";
            Devices.Add(new DeviceRow(device.DeviceId, device.Name, $"Paired {device.PairedAt.ToLocalTime():d}, {seen}"));
        }

        Raise(nameof(HasNoDevices));
    }

    private string DescribeAddresses()
    {
        var addresses = _host.LanAddresses();
        return addresses.Count == 0 ? "No local network found" : string.Join(", ", addresses);
    }
}
