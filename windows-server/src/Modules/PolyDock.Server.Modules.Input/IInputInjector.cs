using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Input;

/// <summary>
/// The only way the Input module touches the desktop, so tests never move the real cursor.
/// Implementations must not throw: a refused injection is dropped.
/// </summary>
public interface IInputInjector
{
    /// <summary>Relative motion in pixels, right and down positive.</summary>
    void MoveMouse(int dx, int dy);

    /// <summary>Wheel units (120 per notch), right and up positive.</summary>
    void Scroll(int horizontal, int vertical);

    void Button(PointerButton button, bool down);

    /// <summary>A Windows virtual key.</summary>
    void Key(ushort virtualKey, bool down);

    /// <summary>One UTF-16 code unit, independent of the keyboard layout.</summary>
    void Unicode(char unit, bool down);
}
