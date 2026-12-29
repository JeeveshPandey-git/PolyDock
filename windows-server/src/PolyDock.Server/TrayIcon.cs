using System.Runtime.InteropServices;
using Drawing = System.Drawing;
using Forms = System.Windows.Forms;

namespace PolyDock.Server;

/// <summary>The notification area icon with its menu and balloon messages.</summary>
internal sealed class TrayIcon : IDisposable
{
    private const int MaxTextLength = 127;

    private readonly Forms.NotifyIcon _icon;
    private readonly Drawing.Icon _image;
    private readonly IntPtr _handle;

    public TrayIcon(Action open, Action pair, Action exit)
    {
        _handle = Draw();
        _image = Drawing.Icon.FromHandle(_handle);

        var menu = new Forms.ContextMenuStrip();
        menu.Items.Add("Open PolyDock", null, (_, _) => open());
        menu.Items.Add("Pair a phone", null, (_, _) => pair());
        menu.Items.Add(new Forms.ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => exit());

        _icon = new Forms.NotifyIcon { Icon = _image, ContextMenuStrip = menu, Visible = true };
        _icon.DoubleClick += (_, _) => open();
        _icon.BalloonTipClicked += (_, _) => open();
    }

    public void SetText(string text) => _icon.Text = text.Length <= MaxTextLength ? text : text[..MaxTextLength];

    public void Notify(string title, string message) =>
        _icon.ShowBalloonTip(5000, title, message, Forms.ToolTipIcon.None);

    /// <summary>Drawn in code, so there is no binary icon file to keep.</summary>
    private static IntPtr Draw()
    {
        using var bitmap = new Drawing.Bitmap(32, 32);
        using (var graphics = Drawing.Graphics.FromImage(bitmap))
        {
            graphics.SmoothingMode = Drawing.Drawing2D.SmoothingMode.AntiAlias;
            using var background = new Drawing.SolidBrush(Drawing.Color.FromArgb(0x4C, 0xC2, 0xFF));
            using var foreground = new Drawing.SolidBrush(Drawing.Color.FromArgb(0x10, 0x20, 0x30));
            using var font = new Drawing.Font("Segoe UI", 20, Drawing.FontStyle.Bold, Drawing.GraphicsUnit.Pixel);
            using var format = new Drawing.StringFormat
            {
                Alignment = Drawing.StringAlignment.Center,
                LineAlignment = Drawing.StringAlignment.Center,
            };
            graphics.FillEllipse(background, 0, 0, 31, 31);
            graphics.DrawString("P", font, foreground, new Drawing.RectangleF(0, 0, 32, 32), format);
        }

        return bitmap.GetHicon();
    }

    public void Dispose()
    {
        _icon.Visible = false;
        _icon.ContextMenuStrip?.Dispose();
        _icon.Dispose();
        _image.Dispose();
        DestroyIcon(_handle);
    }

    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(IntPtr handle);
}
