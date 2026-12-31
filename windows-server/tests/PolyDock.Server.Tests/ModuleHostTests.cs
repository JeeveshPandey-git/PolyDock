using Google.Protobuf;
using PolyDock.Server.Modules;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public class ModuleHostTests
{
    private static CancellationToken Token => TestContext.Current.CancellationToken;

    private sealed class FakeSession(uint id = 1) : IModuleSession
    {
        public List<Envelope> Sent { get; } = [];

        public uint Id => id;

        public string DeviceId => "phone-1";

        public CancellationToken Ended => CancellationToken.None;

        public ValueTask SendAsync(Envelope message, CancellationToken cancellationToken = default)
        {
            Sent.Add(message);
            return ValueTask.CompletedTask;
        }

        public ValueTask SendDatagramAsync(
            StreamType streamType,
            byte streamId,
            DatagramFlags flags,
            ReadOnlySpan<byte> payload,
            Memory<byte> scratch,
            CancellationToken cancellationToken = default) => ValueTask.CompletedTask;
    }

    private sealed class FakeModule(string id, Envelope.BodyOneofCase? message, StreamType stream) : IFeatureModule
    {
        public List<string> Calls { get; } = [];

        /// <summary>The call that throws.</summary>
        public string? FailOn { get; init; }

        public FeatureAvailability Probe { get; init; } = FeatureAvailability.Ready;

        public string Id => id;

        public IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages => message is { } one ? [one] : [];

        public IReadOnlyCollection<StreamType> Streams => [stream];

        public ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken)
        {
            Record("init");
            return ValueTask.FromResult(Probe);
        }

        public ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken) => Done("start");

        public ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken) => Done("stop");

        public ValueTask OnControlAsync(IModuleSession session, Envelope envelope, CancellationToken cancellationToken) =>
            Done("control");

        public void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload) =>
            Record("datagram");

        public void OnPeerStatus(IModuleSession session, FeatureAvailability status) => Record("peer");

        public ValueTask DisposeAsync() => Done("dispose");

        private ValueTask Done(string call)
        {
            Record(call);
            return ValueTask.CompletedTask;
        }

        private void Record(string call)
        {
            Calls.Add(call);
            if (FailOn == call) throw new InvalidOperationException("Test failure.");
        }
    }

    private static DatagramHeader Header(StreamType type) =>
        new(AppVersion.ProtocolVersion, type, DatagramFlags.None, 0, 1, 1, 0, 0, 0, 1);

    private static Envelope Echo(uint requestId = 1) =>
        new() { RequestId = requestId, Diagnostic = new DiagnosticEcho { Data = ByteString.CopyFromUtf8("hi") } };

    private static FakeModule Diagnostic(string? failOn = null) =>
        new("fake", Envelope.BodyOneofCase.Diagnostic, StreamType.Diagnostic) { FailOn = failOn };

    private static FakeModule Pointer() => new("pointer", null, StreamType.PointerMotion);

    [Fact]
    public async Task Routes_by_message_and_stream_and_runs_the_lifecycle_in_order()
    {
        var host = new ModuleHost();
        var echo = Diagnostic();
        var pointer = Pointer();
        host.Register(echo);
        host.Register(pointer);
        var session = new FakeSession();

        await host.OpenAsync(session, Token);
        Assert.True(await host.DispatchControlAsync(session, Echo(), Token));
        Assert.True(host.DispatchDatagram(session, Header(StreamType.PointerMotion), [1]));
        Assert.True(await host.DispatchControlAsync(
            session,
            new Envelope { Stream = new StreamControl { StreamType = (uint)StreamType.PointerMotion } },
            Token));
        await host.CloseAsync(session);
        await host.CloseAsync(session);
        await host.DisposeAsync();

        Assert.Equal(new[] { "init", "start", "control", "stop", "dispose" }, echo.Calls);
        Assert.Equal(new[] { "init", "start", "datagram", "control", "stop", "dispose" }, pointer.Calls);
    }

    [Fact]
    public async Task Tells_the_phone_what_is_available_and_records_what_the_phone_says()
    {
        var host = new ModuleHost();
        var echo = Diagnostic();
        host.Register(echo);
        host.Register(new FakeModule("microphone", null, StreamType.MicAudio)
        {
            Probe = FeatureAvailability.Unavailable("No virtual cable.", "vb-cable"),
        });
        var session = new FakeSession();

        await host.OpenAsync(session, Token);
        await host.DispatchControlAsync(
            session,
            new Envelope { FeatureStatus = new FeatureStatus { FeatureId = "fake", State = FeatureState.Degraded } },
            Token);

        Assert.Equal(new[] { "fake", "microphone" }, session.Sent.Select(m => m.FeatureStatus.FeatureId));
        var missing = session.Sent[1].FeatureStatus;
        Assert.Equal(FeatureState.Unavailable, missing.State);
        Assert.Equal("vb-cable", missing.SetupGuideId);
        Assert.Equal(FeatureState.Degraded, host.PeerAvailability(session.Id, "fake")!.State);
        Assert.Contains("peer", echo.Calls);
        Assert.False(host.DispatchDatagram(session, Header(StreamType.MicAudio), [1]));
    }

    [Theory]
    [InlineData("init")]
    [InlineData("start")]
    [InlineData("control")]
    [InlineData("datagram")]
    public async Task A_failing_module_is_disabled_alone(string failOn)
    {
        var host = new ModuleHost();
        host.Register(Diagnostic(failOn));
        var pointer = Pointer();
        host.Register(pointer);
        var session = new FakeSession();

        await host.OpenAsync(session, Token);
        await host.DispatchControlAsync(session, Echo(), Token);
        host.DispatchDatagram(session, Header(StreamType.Diagnostic), [0]);

        Assert.Equal(FeatureState.Unavailable, host.Availability("fake")!.State);
        Assert.False(await host.DispatchControlAsync(session, Echo(), Token));
        Assert.True(host.DispatchDatagram(session, Header(StreamType.PointerMotion), [1]));
    }

    [Fact]
    public async Task Nothing_is_delivered_without_an_open_session()
    {
        var host = new ModuleHost();
        host.Register(Diagnostic());
        var session = new FakeSession();

        Assert.False(await host.DispatchControlAsync(session, Echo(), Token));
        Assert.False(host.DispatchDatagram(session, Header(StreamType.Diagnostic), [0]));
    }

    [Fact]
    public void Two_modules_cannot_claim_the_same_route()
    {
        var host = new ModuleHost();
        host.Register(Diagnostic());

        Assert.Throws<ArgumentException>(() => host.Register(Diagnostic()));
        Assert.Throws<ArgumentException>(() => host.Register(
            new FakeModule("other", Envelope.BodyOneofCase.Diagnostic, StreamType.Stylus)));
        Assert.Throws<ArgumentException>(() => host.Register(
            new FakeModule("other", null, StreamType.Diagnostic)));
        Assert.Throws<ArgumentException>(() => host.Register(
            new FakeModule("other", Envelope.BodyOneofCase.Ping, StreamType.Stylus)));
    }

    [Fact]
    public async Task The_diagnostic_module_echoes_through_a_real_server()
    {
        await using var host = new ModuleHost();
        host.Register(new DiagnosticModule());
        await using var server = TestServer.Start(modules: host);
        var key = server.Trust("phone-1");
        await using var phone = await TestPhone.ConnectAsync(server, Token);
        var ok = (await phone.AuthenticateAsync(server, ConnectionRole.Control, "phone-1", key, Token))!;

        var status = (await phone.ReadAsync(Token))!.FeatureStatus;
        Assert.Equal(DiagnosticModule.ModuleId, status.FeatureId);
        Assert.Equal(FeatureState.Ready, status.State);

        await phone.SendAsync(Echo(requestId: 5), Token);
        var reply = (await phone.ReadAsync(Token))!;
        Assert.Equal(5u, reply.RequestId);
        Assert.True(reply.Diagnostic.Reply);
        Assert.Equal("hi", reply.Diagnostic.Data.ToStringUtf8());

        var keys = DatagramKeys.Derive(ok.UdpSecret.Span, ok.SessionId);
        using var sealer = new DatagramSealer(keys.ClientToServer, AppVersion.ProtocolVersion, ok.SessionId);
        using var opener = new DatagramOpener(keys.ServerToClient, AppVersion.ProtocolVersion, ok.SessionId);
        using var udp = new System.Net.Sockets.UdpClient(System.Net.Sockets.AddressFamily.InterNetwork);
        udp.Connect(System.Net.IPAddress.Loopback, server.Server.UdpPort);
        var datagram = new byte[DatagramHeader.MaxDatagramSize];
        var length = sealer.Seal(StreamType.Diagnostic, 0, DatagramFlags.None, 1, [0, 7, 8], datagram);
        await udp.SendAsync(datagram.AsMemory(0, length), Token);

        var plaintext = new byte[DatagramHeader.MaxDatagramSize];
        while (true)
        {
            var packet = await udp.ReceiveAsync(Token).AsTask().WaitAsync(TimeSpan.FromSeconds(5), Token);
            Assert.True(opener.TryOpen(packet.Buffer, plaintext, out var header));
            if (header.StreamType == StreamType.Keepalive) continue;
            Assert.Equal(StreamType.Diagnostic, header.StreamType);
            Assert.Equal(new byte[] { 1, 7, 8 }, plaintext[..header.PayloadLength]);
            break;
        }
    }
}
