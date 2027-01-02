using System.Globalization;
using Google.Protobuf;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class GamepadVectorTests
{
    private static readonly Vectors Golden = Vectors.Gamepad;

    private static Envelope Wrap(GamepadMessage message) => new() { Gamepad = message };

    private static Envelope Message(string name) => name switch
    {
        "attach" => Wrap(new GamepadMessage { Attach = new GamepadAttach() }),
        "detach" => Wrap(new GamepadMessage { Detach = new GamepadDetach() }),
        "attached" => Wrap(new GamepadMessage
        {
            Status = new GamepadStatus { State = GamepadDriverState.Attached, Enabled = true, Capabilities = 3 },
        }),
        "missing" => Wrap(new GamepadMessage
        {
            Status = new GamepadStatus
            {
                State = GamepadDriverState.DriverMissing,
                Enabled = true,
                Reason = "ViGEmBus driver not detected",
            },
        }),
        "rumble" => Wrap(new GamepadMessage { Rumble = new GamepadRumble { LargeMotor = 255, SmallMotor = 64 } }),
        _ => throw new ArgumentOutOfRangeException(nameof(name)),
    };

    [Theory]
    [InlineData("attach")]
    [InlineData("detach")]
    [InlineData("attached")]
    [InlineData("missing")]
    [InlineData("rumble")]
    public void Messages_match_the_golden_bytes(string name)
    {
        Assert.Equal(Golden.Bytes(name), Message(name).ToByteArray());
        Assert.Equal(Message(name), Envelope.Parser.ParseFrom(Golden.Bytes(name)));
    }

    [Theory]
    [InlineData("mixed")]
    [InlineData("extremes")]
    [InlineData("neutral")]
    public void Controller_state_matches_the_golden_bytes(string name)
    {
        long Field(string field) => long.Parse(Golden.Text($"{name}.{field}"), CultureInfo.InvariantCulture);
        var expected = new GamepadReport(
            (GamepadButtons)Field("buttons"), (byte)Field("leftTrigger"), (byte)Field("rightTrigger"),
            (short)Field("leftX"), (short)Field("leftY"), (short)Field("rightX"), (short)Field("rightY"));

        var written = new byte[GamepadReport.Size];
        expected.Write(written, (uint)Field("sequence"));

        Assert.Equal(Golden.Bytes($"{name}.payload"), written);
        Assert.True(GamepadReport.TryRead(written, out var sequence, out var read));
        Assert.Equal((uint)Field("sequence"), sequence);
        Assert.Equal(expected, read);
    }

    [Fact]
    public void A_wrong_length_is_refused_and_the_reserved_bit_is_ignored()
    {
        Assert.False(GamepadReport.TryRead(new byte[GamepadReport.Size - 1], out _, out _));
        Assert.False(GamepadReport.TryRead(new byte[GamepadReport.Size + 1], out _, out _));

        var payload = new byte[GamepadReport.Size];
        payload[4] = 0x80;
        Assert.True(GamepadReport.TryRead(payload, out _, out var report));
        Assert.Equal(GamepadButtons.None, report.Buttons);
    }
}
