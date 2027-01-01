using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Input;

/// <summary>Translates protocol keys to Windows virtual keys.</summary>
public static class VirtualKeys
{
    public const ushort Backspace = 0x08;
    public const ushort Tab = 0x09;
    public const ushort Enter = 0x0D;
    public const ushort Shift = 0x10;
    public const ushort Control = 0x11;
    public const ushort Alt = 0x12;
    public const ushort Escape = 0x1B;
    public const ushort Space = 0x20;
    public const ushort PageUp = 0x21;
    public const ushort PageDown = 0x22;
    public const ushort End = 0x23;
    public const ushort Home = 0x24;
    public const ushort Left = 0x25;
    public const ushort Up = 0x26;
    public const ushort Right = 0x27;
    public const ushort Down = 0x28;
    public const ushort Insert = 0x2D;
    public const ushort Delete = 0x2E;
    public const ushort B = 0x42;
    public const ushort W = 0x57;
    public const ushort LeftWindows = 0x5B;
    public const ushort F1 = 0x70;
    public const ushort F5 = 0x74;

    /// <summary>Null for a key this build does not know.</summary>
    public static ushort? From(KeyCode key) => key switch
    {
        KeyCode.Escape => Escape,
        KeyCode.Tab => Tab,
        KeyCode.Enter => Enter,
        KeyCode.Backspace => Backspace,
        KeyCode.Delete => Delete,
        KeyCode.Insert => Insert,
        KeyCode.Home => Home,
        KeyCode.End => End,
        KeyCode.PageUp => PageUp,
        KeyCode.PageDown => PageDown,
        KeyCode.ArrowLeft => Left,
        KeyCode.ArrowUp => Up,
        KeyCode.ArrowRight => Right,
        KeyCode.ArrowDown => Down,
        KeyCode.Space => Space,
        KeyCode.Control => Control,
        KeyCode.Alt => Alt,
        KeyCode.Shift => Shift,
        KeyCode.Meta => LeftWindows,
        >= KeyCode.F1 and <= KeyCode.F12 => (ushort)(F1 + (key - KeyCode.F1)),
        _ => null,
    };

    /// <summary>ASCII letters and digits only: anything else depends on the keyboard layout.</summary>
    public static ushort? FromCharacter(uint character) => character switch
    {
        >= 'a' and <= 'z' => (ushort)(character - 'a' + 'A'),
        >= 'A' and <= 'Z' => (ushort)character,
        >= '0' and <= '9' => (ushort)character,
        _ => null,
    };

    /// <summary>Keys that need KEYEVENTF_EXTENDEDKEY, or Windows reads them as numeric pad keys.</summary>
    public static bool IsExtended(ushort virtualKey) =>
        virtualKey is (>= PageUp and <= Down) or Insert or Delete or LeftWindows;
}
