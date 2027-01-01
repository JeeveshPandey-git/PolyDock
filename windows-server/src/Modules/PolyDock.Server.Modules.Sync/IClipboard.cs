namespace PolyDock.Server.Modules.Sync;

/// <summary>The PC's text clipboard. Behind an interface so tests never touch the real one.</summary>
public interface IClipboard
{
    /// <summary>Raised whenever the clipboard content changes, including by our own writes.</summary>
    event Action? Changed;

    /// <summary>Null when there is no text, it cannot be read, or it is marked private.</summary>
    string? ReadText();

    /// <summary>Must not block the caller on the UI thread; it is called from network threads.</summary>
    void WriteText(string text);
}
