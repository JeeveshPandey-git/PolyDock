using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Input;

/// <summary>
/// Injects with Win32 SendInput. Allocates nothing. Windows silently refuses injection into
/// elevated windows and the secure desktop, so the result is ignored.
/// </summary>
[SupportedOSPlatform("windows")]
public sealed class SendInputInjector : IInputInjector
{
    private const uint InputMouse = 0;
    private const uint InputKeyboard = 1;

    private const uint MouseMove = 0x0001;
    private const uint MouseLeftDown = 0x0002;
    private const uint MouseLeftUp = 0x0004;
    private const uint MouseRightDown = 0x0008;
    private const uint MouseRightUp = 0x0010;
    private const uint MouseMiddleDown = 0x0020;
    private const uint MouseMiddleUp = 0x0040;
    private const uint MouseWheel = 0x0800;
    private const uint MouseHorizontalWheel = 0x1000;

    private const uint KeyExtended = 0x0001;
    private const uint KeyUp = 0x0002;
    private const uint KeyUnicode = 0x0004;

    public void MoveMouse(int dx, int dy) => Mouse(MouseMove, dx, dy, 0);

    public void Scroll(int horizontal, int vertical)
    {
        if (vertical != 0) Mouse(MouseWheel, 0, 0, vertical);
        if (horizontal != 0) Mouse(MouseHorizontalWheel, 0, 0, horizontal);
    }

    public void Button(PointerButton button, bool down)
    {
        uint flags = button switch
        {
            PointerButton.Left => down ? MouseLeftDown : MouseLeftUp,
            PointerButton.Right => down ? MouseRightDown : MouseRightUp,
            PointerButton.Middle => down ? MouseMiddleDown : MouseMiddleUp,
            _ => 0,
        };
        if (flags != 0) Mouse(flags, 0, 0, 0);
    }

    public void Key(ushort virtualKey, bool down)
    {
        var flags = down ? 0 : KeyUp;
        if (VirtualKeys.IsExtended(virtualKey)) flags |= KeyExtended;
        // Games and remote desktop clients read the scan code, not the virtual key.
        Keyboard(virtualKey, (ushort)MapVirtualKey(virtualKey, 0), flags);
    }

    public void Unicode(char unit, bool down) => Keyboard(0, unit, KeyUnicode | (down ? 0 : KeyUp));

    private static void Mouse(uint flags, int dx, int dy, int data)
    {
        var input = new Input { Type = InputMouse };
        input.Data.Mouse = new MouseInput { Dx = dx, Dy = dy, MouseData = data, Flags = flags };
        _ = SendInput(1, ref input, Marshal.SizeOf<Input>());
    }

    private static void Keyboard(ushort virtualKey, ushort scan, uint flags)
    {
        var input = new Input { Type = InputKeyboard };
        input.Data.Keyboard = new KeyboardInput { VirtualKey = virtualKey, Scan = scan, Flags = flags };
        _ = SendInput(1, ref input, Marshal.SizeOf<Input>());
    }

    // The union sits in its own struct, so the padding is right on 32 and 64 bit.
    [StructLayout(LayoutKind.Sequential)]
    private struct Input
    {
        public uint Type;
        public InputUnion Data;
    }

    [StructLayout(LayoutKind.Explicit)]
    private struct InputUnion
    {
        // The largest member, so it fixes the size SendInput expects.
        [FieldOffset(0)] public MouseInput Mouse;
        [FieldOffset(0)] public KeyboardInput Keyboard;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct MouseInput
    {
        public int Dx;
        public int Dy;
        public int MouseData;
        public uint Flags;
        public uint Time;
        public nint ExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct KeyboardInput
    {
        public ushort VirtualKey;
        public ushort Scan;
        public uint Flags;
        public uint Time;
        public nint ExtraInfo;
    }

    [DllImport("user32.dll", SetLastError = true)]
    private static extern uint SendInput(uint count, ref Input inputs, int size);

    [DllImport("user32.dll", EntryPoint = "MapVirtualKeyW")]
    private static extern uint MapVirtualKey(uint code, uint mapType);
}
