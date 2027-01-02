using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Exceptions;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;
using PolyDock.Server.Protocol;

namespace PolyDock.Server.Modules.Gamepad;

/// <summary>Virtual Xbox 360 controllers through an installed ViGEmBus driver.</summary>
public sealed class ViGEmBackend : IGamepadBackend
{
    public const string MissingReason = "ViGEmBus driver not detected";

    public GamepadProbe Probe()
    {
        try
        {
            using var client = new ViGEmClient();
            return new GamepadProbe(true);
        }
        catch (Exception exception)
        {
            return new GamepadProbe(false, Describe(exception));
        }
    }

    public IVirtualGamepad Create()
    {
        try
        {
            return new Pad();
        }
        catch (Exception exception)
        {
            throw new GamepadBackendException(Describe(exception), exception);
        }
    }

    // The native loader can fail in several ways, so every failure is turned into a reason.
    private static string Describe(Exception exception) => exception switch
    {
        VigemBusNotFoundException => MissingReason,
        VigemBusVersionMismatchException => "The installed ViGEmBus driver is the wrong version",
        VigemBusAccessFailedException => "ViGEmBus could not be opened",
        _ => $"The virtual controller could not be created ({exception.GetType().Name})",
    };

    private sealed class Pad : IVirtualGamepad
    {
        private readonly ViGEmClient _client;
        private readonly IXbox360Controller _controller;

        public Pad()
        {
            _client = new ViGEmClient();
            try
            {
                _controller = _client.CreateXbox360Controller();
                _controller.AutoSubmitReport = false;
                _controller.FeedbackReceived += OnFeedback;
                _controller.Connect();
            }
            catch
            {
                _client.Dispose();
                throw;
            }
        }

        public event Action<byte, byte>? Rumble;

        public void Submit(in GamepadReport report)
        {
            var buttons = report.Buttons;
            Set(Xbox360Button.A, buttons, GamepadButtons.A);
            Set(Xbox360Button.B, buttons, GamepadButtons.B);
            Set(Xbox360Button.X, buttons, GamepadButtons.X);
            Set(Xbox360Button.Y, buttons, GamepadButtons.Y);
            Set(Xbox360Button.LeftShoulder, buttons, GamepadButtons.LeftShoulder);
            Set(Xbox360Button.RightShoulder, buttons, GamepadButtons.RightShoulder);
            Set(Xbox360Button.Back, buttons, GamepadButtons.Back);
            Set(Xbox360Button.Start, buttons, GamepadButtons.Start);
            Set(Xbox360Button.Guide, buttons, GamepadButtons.Guide);
            Set(Xbox360Button.LeftThumb, buttons, GamepadButtons.LeftThumb);
            Set(Xbox360Button.RightThumb, buttons, GamepadButtons.RightThumb);
            Set(Xbox360Button.Up, buttons, GamepadButtons.Up);
            Set(Xbox360Button.Down, buttons, GamepadButtons.Down);
            Set(Xbox360Button.Left, buttons, GamepadButtons.Left);
            Set(Xbox360Button.Right, buttons, GamepadButtons.Right);
            _controller.SetSliderValue(Xbox360Slider.LeftTrigger, report.LeftTrigger);
            _controller.SetSliderValue(Xbox360Slider.RightTrigger, report.RightTrigger);
            _controller.SetAxisValue(Xbox360Axis.LeftThumbX, report.LeftX);
            _controller.SetAxisValue(Xbox360Axis.LeftThumbY, report.LeftY);
            _controller.SetAxisValue(Xbox360Axis.RightThumbX, report.RightX);
            _controller.SetAxisValue(Xbox360Axis.RightThumbY, report.RightY);
            _controller.SubmitReport();
        }

        public void Dispose()
        {
            _controller.FeedbackReceived -= OnFeedback;
            // Each step is tried even if an earlier one fails.
            Try(() => Submit(default));
            Try(_controller.Disconnect);
            Try(() => (_controller as IDisposable)?.Dispose());
            Try(_client.Dispose);
        }

        private void Set(Xbox360Button target, GamepadButtons pressed, GamepadButtons button) =>
            _controller.SetButtonState(target, (pressed & button) != 0);

        private void OnFeedback(object sender, Xbox360FeedbackReceivedEventArgs args) =>
            Rumble?.Invoke(args.LargeMotor, args.SmallMotor);

        private static void Try(Action action)
        {
            try
            {
                action();
            }
            catch (Exception)
            {
                // The driver may already be gone.
            }
        }
    }
}
