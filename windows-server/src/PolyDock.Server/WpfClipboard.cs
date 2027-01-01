using System.Runtime.InteropServices;
using System.Windows.Interop;
using System.Windows.Threading;
using PolyDock.Server.Modules.Sync;
using WpfClip = System.Windows.Clipboard;

namespace PolyDock.Server;

/// <summary>
/// The Windows clipboard, watched with AddClipboardFormatListener on a message-only window.
/// Create and read on the UI thread; writing is safe from any thread.
/// </summary>
public sealed partial class WpfClipboard : IClipboard, IDisposable
{
    private const int ClipboardUpdate = 0x031D;
    private static readonly IntPtr MessageOnly = new(-3);

    // Password managers set this to keep a secret away from clipboard monitors.
    private const string Private = "ExcludeClipboardContentFromMonitorProcessing";

    private readonly Dispatcher _dispatcher = Dispatcher.CurrentDispatcher;
    private readonly HwndSource _window;

    public WpfClipboard()
    {
        _window = new HwndSource(new HwndSourceParameters("PolyDock clipboard") { ParentWindow = MessageOnly });
        _window.AddHook(Hook);
        AddClipboardFormatListener(_window.Handle);
    }

    public event Action? Changed;

    public string? ReadText()
    {
        if (!_dispatcher.CheckAccess()) return _dispatcher.Invoke(ReadText);
        return Retry(() => !WpfClip.ContainsData(Private) && WpfClip.ContainsText() ? WpfClip.GetText() : null);
    }

    public void WriteText(string text) => _dispatcher.BeginInvoke(() => Retry<object?>(() =>
    {
        WpfClip.SetText(text);
        return null;
    }));

    public void Dispose()
    {
        if (_window.IsDisposed) return;
        RemoveClipboardFormatListener(_window.Handle);
        _window.Dispose();
    }

    // Another program may hold the clipboard open for a moment.
    private static T? Retry<T>(Func<T?> action)
    {
        for (var attempt = 0; attempt < 5; attempt++)
        {
            try
            {
                return action();
            }
            catch (ExternalException)
            {
                Thread.Sleep(20);
            }
        }

        return default;
    }

    private IntPtr Hook(IntPtr window, int message, IntPtr wide, IntPtr low, ref bool handled)
    {
        if (message == ClipboardUpdate) Changed?.Invoke();
        return IntPtr.Zero;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool AddClipboardFormatListener(IntPtr window);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool RemoveClipboardFormatListener(IntPtr window);
}
