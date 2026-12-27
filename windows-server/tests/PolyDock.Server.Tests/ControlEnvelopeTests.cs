using Google.Protobuf;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class ControlEnvelopeTests
{
    private static Envelope GoldenHello() => new()
    {
        RequestId = 1,
        Hello = new Hello
        {
            Role = ConnectionRole.Control,
            DeviceId = "test-device",
            ClientNonce = ByteString.CopyFrom(Enumerable.Range(0, 32).Select(i => (byte)i).ToArray()),
            ProtocolVersion = 1,
            VersionName = "9.9.9-test",
            Codename = "Vector",
        },
    };

    [Fact]
    public void Hello_serialises_to_the_golden_bytes()
    {
        Assert.Equal(Vectors.Control.Bytes("hello"), GoldenHello().ToByteArray());
    }

    [Fact]
    public void Golden_bytes_parse_back_to_the_same_message()
    {
        var parsed = Envelope.Parser.ParseFrom(Vectors.Control.Bytes("hello"));

        Assert.Equal(GoldenHello(), parsed);
        Assert.Equal(Envelope.BodyOneofCase.Hello, parsed.BodyCase);
    }
}
