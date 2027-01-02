using PolyDock.Server.Protocol;

namespace PolyDock.Server.Modules.Gamepad;

/// <summary>Whether virtual controllers can be created on this PC, and if not, why.</summary>
public readonly record struct GamepadProbe(bool Available, string? Reason = null);

/// <summary>The controller could not be plugged in.</summary>
public sealed class GamepadBackendException(string message, Exception? inner = null) : Exception(message, inner);

/// <summary>The virtual controller driver, behind an interface so tests need none.</summary>
public interface IGamepadBackend
{
    /// <summary>Never throws: a missing driver is an answer.</summary>
    GamepadProbe Probe();

    /// <summary>A controller that is already plugged in.</summary>
    /// <exception cref="GamepadBackendException">It could not be created.</exception>
    IVirtualGamepad Create();
}

/// <summary>One plugged-in controller. Disposing unplugs it.</summary>
public interface IVirtualGamepad : IDisposable
{
    /// <summary>Large and small motor, 0 to 255. Raised on a driver thread.</summary>
    event Action<byte, byte>? Rumble;

    void Submit(in GamepadReport report);
}
