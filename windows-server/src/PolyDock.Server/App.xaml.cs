using System.IO;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Threading;
using PolyDock.Server.ViewModels;

namespace PolyDock.Server;

/// <summary>Wires the server, the window and the tray icon together.</summary>
public partial class App : System.Windows.Application
{
    private const string Title = "PolyDock";

    private Mutex? _singleInstance;
    private AppHost? _host;
    private WpfClipboard? _clipboard;
    private MainViewModel? _viewModel;
    private MainWindow? _window;
    private TrayIcon? _tray;
    private DispatcherTimer? _timer;
    private bool _exiting;
    private bool _toldAboutTray;

    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);

        _singleInstance = new Mutex(initiallyOwned: true, @"Local\PolyDock.Server", out var first);
        if (!first)
        {
            ShowMessage("PolyDock is already running. Look for its icon in the system tray.", MessageBoxImage.Information);
            Shutdown();
            return;
        }

        var dataDirectory = Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PolyDock");
        try
        {
            _clipboard = new WpfClipboard();
            _host = new AppHost(dataDirectory, new DpapiSecretProtector(), _clipboard);
        }
        catch (Exception exception) when (exception is InvalidDataException or CryptographicException
            or IOException or UnauthorizedAccessException)
        {
            ShowMessage($"PolyDock cannot read its data in {dataDirectory}.\n\n{exception.Message}", MessageBoxImage.Error);
            Shutdown(1);
            return;
        }

        DispatcherUnhandledException += OnUnhandledException;

        _viewModel = new MainViewModel(_host, action => Dispatcher.BeginInvoke(action), QrImage.Png, Confirm);
        _window = new MainWindow { DataContext = _viewModel };
        _window.Closing += (_, args) =>
        {
            if (_exiting) return;
            args.Cancel = true;
            if (_viewModel.KeepRunningInTray) HideToTray();
            else Dispatcher.BeginInvoke(ExitApplication);
        };
        _window.StateChanged += (_, _) =>
        {
            if (_window.WindowState == WindowState.Minimized && _viewModel.KeepRunningInTray) HideToTray();
        };

        _tray = new TrayIcon(ShowWindow, PairFromTray, ExitApplication);
        _viewModel.Notification += _tray.Notify;
        _viewModel.PropertyChanged += (_, args) =>
        {
            if (args.PropertyName == nameof(MainViewModel.ConnectionSummary)) UpdateTrayText();
        };

        _timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _timer.Tick += (_, _) => _viewModel.Tick();
        _timer.Start();

        _viewModel.Start();
        UpdateTrayText();
        _window.Show();
    }

    private void UpdateTrayText() => _tray?.SetText($"{AppVersion.DisplayString}\n{_viewModel?.ConnectionSummary}");

    private void ShowWindow()
    {
        if (_window is null) return;
        _window.Show();
        if (_window.WindowState == WindowState.Minimized) _window.WindowState = WindowState.Normal;
        _window.Activate();
    }

    private void HideToTray()
    {
        _viewModel?.LeavePairing();
        _window?.Hide();
        if (_toldAboutTray) return;
        _toldAboutTray = true;
        _tray?.Notify(Title, "Still running here, so your phone can stay connected.");
    }

    private void PairFromTray()
    {
        _viewModel?.ShowPairing();
        ShowWindow();
    }

    private void ExitApplication()
    {
        _exiting = true;
        Shutdown();
    }

    protected override void OnSessionEnding(SessionEndingCancelEventArgs e)
    {
        _exiting = true;
        base.OnSessionEnding(e);
    }

    protected override void OnExit(ExitEventArgs e)
    {
        _timer?.Stop();
        _tray?.Dispose();
        if (_host is { } host)
        {
            // Off the UI thread, so nothing waits on the dispatcher while we block it.
            Task.Run(() => host.DisposeAsync().AsTask()).Wait(TimeSpan.FromSeconds(8));
        }

        _clipboard?.Dispose();
        _singleInstance?.Dispose();
        base.OnExit(e);
    }

    private bool Confirm(string question) =>
        System.Windows.MessageBox.Show(_window!, question, Title, MessageBoxButton.YesNo, MessageBoxImage.Question)
        == MessageBoxResult.Yes;

    private static void ShowMessage(string text, MessageBoxImage image) =>
        System.Windows.MessageBox.Show(text, Title, MessageBoxButton.OK, image);

    private void OnUnhandledException(object sender, DispatcherUnhandledExceptionEventArgs e)
    {
        _host?.Log.Warn($"Unexpected error: {e.Exception}");
        ShowMessage($"Something went wrong: {e.Exception.Message}", MessageBoxImage.Warning);
        e.Handled = true;
    }
}
