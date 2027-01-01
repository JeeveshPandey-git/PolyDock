using Google.Protobuf;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class InputVectorTests
{
    private static readonly Vectors Golden = Vectors.Input;

    private static Envelope Wrap(InputMessage input) => new() { Input = input };

    private static Envelope Message(string name) => name switch
    {
        "button" => Wrap(new InputMessage
        {
            PointerButton = new InputPointerButton { Button = PointerButton.Left, Action = InputAction.Down },
        }),
        "key" => Wrap(new InputMessage
        {
            Key = new InputKey
            {
                Character = 'c',
                Action = InputAction.Tap,
                Modifiers = (uint)InputModifier.Control,
            },
        }),
        "special" => Wrap(new InputMessage
        {
            Key = new InputKey { Key = KeyCode.Escape, Action = InputAction.Tap },
        }),
        "text" => Wrap(new InputMessage { Text = new InputText { Text = "Hi é😀\n" } }),
        "presentation" => Wrap(new InputMessage
        {
            Presentation = new InputPresentation { Action = PresentationAction.Next },
        }),
        "releaseAll" => Wrap(new InputMessage { ReleaseAll = new InputReleaseAll() }),
        "state" => Wrap(new InputMessage { State = new InputState { Enabled = true, Capabilities = 31 } }),
        _ => throw new ArgumentOutOfRangeException(nameof(name)),
    };

    [Theory]
    [InlineData("button")]
    [InlineData("key")]
    [InlineData("special")]
    [InlineData("text")]
    [InlineData("presentation")]
    [InlineData("releaseAll")]
    [InlineData("state")]
    public void Messages_match_the_golden_bytes(string name)
    {
        Assert.Equal(Golden.Bytes(name), Message(name).ToByteArray());
        Assert.Equal(Message(name), Envelope.Parser.ParseFrom(Golden.Bytes(name)));
    }

    [Theory]
    [InlineData("motion")]
    [InlineData("extremes")]
    public void Pointer_motion_matches_the_golden_bytes(string name)
    {
        short Field(string field) => short.Parse(
            Golden.Text($"{name}.{field}"), System.Globalization.CultureInfo.InvariantCulture);
        var expected = new PointerMotion(Field("dx"), Field("dy"), Field("scrollX"), Field("scrollY"));

        var written = new byte[PointerMotion.Size];
        expected.Write(written);

        Assert.Equal(Golden.Bytes($"{name}.payload"), written);
        Assert.True(PointerMotion.TryRead(written, out var read));
        Assert.Equal(expected, read);
    }

    [Fact]
    public void Pointer_motion_of_the_wrong_length_is_refused()
    {
        Assert.False(PointerMotion.TryRead(new byte[PointerMotion.Size - 1], out _));
        Assert.False(PointerMotion.TryRead(new byte[PointerMotion.Size + 1], out _));
    }
}
