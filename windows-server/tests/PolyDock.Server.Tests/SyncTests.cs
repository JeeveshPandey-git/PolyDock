using System.Security.Cryptography;
using System.Text;
using Google.Protobuf;
using PolyDock.Server.Modules;
using PolyDock.Server.Modules.Sync;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Tests;

public sealed class SyncVectorTests
{
    private static readonly Vectors Sync = Vectors.Sync;

    private static string Utf8(string key) => Encoding.UTF8.GetString(Sync.Bytes(key));

    private static string Encode(SyncMessage message) =>
        Convert.ToHexStringLower(new Envelope { Sync = message }.ToByteArray());

    [Fact]
    public void ControlMessagesMatchTheGoldenBytes()
    {
        var text = Utf8("clipboard.text");
        var id = Sync.Number("file.transferId");
        Assert.Equal(Sync.Text("clipboard.envelope"), Encode(new SyncMessage
        {
            Clipboard = new ClipboardText
            {
                Text = text,
                Sequence = Sync.Number("clipboard.sequence"),
                Sha256 = ByteString.CopyFrom(ClipboardGuard.Hash(text)),
            },
        }));
        Assert.Equal(Sync.Text("offer.envelope"), Encode(new SyncMessage
        {
            Offer = new FileOffer
            {
                TransferId = id,
                Name = Sync.Text("file.name"),
                Size = (ulong)Sync.Bytes("file.data").Length,
                MimeType = Sync.Text("file.mimeType"),
                Sha256 = ByteString.CopyFrom(SHA256.HashData(Sync.Bytes("file.data"))),
            },
        }));
        Assert.Equal(Sync.Text("answer.envelope"), Encode(new SyncMessage
        {
            Answer = new FileAnswer { TransferId = id, Accept = true },
        }));
        Assert.Equal(Sync.Text("complete.envelope"), Encode(new SyncMessage
        {
            Complete = new FileComplete { TransferId = id, Ok = true },
        }));
        Assert.Equal(Sync.Text("cancel.envelope"), Encode(new SyncMessage
        {
            Cancel = new FileCancel { TransferId = id, Reason = "user" },
        }));
    }

    [Fact]
    public async Task BulkFramingMatchesTheGoldenBytes()
    {
        var token = TestContext.Current.CancellationToken;
        Assert.Equal(
            Sync.Bytes("bulk.uploadHeader"),
            BulkFraming.Header(BulkDirection.Upload, Sync.Number("file.transferId")));
        Assert.Equal(
            Sync.Bytes("bulk.downloadHeader"),
            BulkFraming.Header(BulkDirection.Download, Sync.Number("bulk.downloadId")));

        var data = Sync.Bytes("file.data");
        var wire = new MemoryStream();
        await BulkFraming.SendAsync(wire, new MemoryStream(data), data.Length, _ => { }, TimeSpan.FromSeconds(5), token);
        Assert.Equal(Sync.Bytes("bulk.body"), wire.ToArray());

        var saved = new MemoryStream();
        wire.Position = 0;
        var hash = await BulkFraming.ReceiveAsync(wire, saved, data.Length, _ => { }, TimeSpan.FromSeconds(5), token);
        Assert.Equal(data, saved.ToArray());
        Assert.Equal(Sync.Bytes("file.sha256"), hash);
    }

    [Theory]
    [InlineData(-1)]
    [InlineData(1)]
    public async Task BulkRejectsASizeThatDiffersFromTheOffer(int difference)
    {
        var size = Sync.Bytes("file.data").Length + difference;
        await Assert.ThrowsAsync<InvalidDataException>(() => BulkFraming.ReceiveAsync(
            new MemoryStream(Sync.Bytes("bulk.body")), new MemoryStream(), size, _ => { },
            TimeSpan.FromSeconds(5), TestContext.Current.CancellationToken));
    }

    [Fact]
    public void FileNamesAreSanitisedLikeAndroid()
    {
        for (var i = 0; i < (int)Sync.Number("name.count"); i++)
        {
            Assert.Equal(Utf8($"name.{i}.out"), FileNames.Sanitize(Utf8($"name.{i}.in")));
        }

        Assert.Equal(new string('a', 145) + ".jpeg", FileNames.Sanitize(new string('a', 200) + ".jpeg"));
    }

    [Fact]
    public void GuardIgnoresLineEndings()
    {
        var guard = new ClipboardGuard();
        Assert.Equal(Sync.Bytes("clipboard.sha256"), ClipboardGuard.Hash(Utf8("clipboard.text")));
        Assert.True(guard.Changed(Utf8("clipboard.text")));
        Assert.False(guard.Changed(Utf8("clipboard.crlfText")));
        Assert.True(guard.Changed("something else"));
    }
}

public sealed class SyncModuleTests : IAsyncDisposable
{
    private const ulong PhoneId = 11;

    private readonly TempFolder _folder = new();
    private readonly FakeClipboard _clipboard = new();
    private readonly FakeSession _session = new();
    private readonly SyncModule _module;

    public SyncModuleTests() => _module = new SyncModule(_clipboard, _folder.Path);

    private static CancellationToken Token => TestContext.Current.CancellationToken;

    public async ValueTask DisposeAsync()
    {
        await _module.DisposeAsync();
        _folder.Dispose();
    }

    private ValueTask ReceiveAsync(SyncMessage message) =>
        _module.OnControlAsync(_session, new Envelope { Sync = message }, Token);

    private static SyncMessage Text(string text, ulong sequence) => new()
    {
        Clipboard = new ClipboardText
        {
            Text = text,
            Sequence = sequence,
            Sha256 = ByteString.CopyFrom(ClipboardGuard.Hash(text)),
        },
    };

    private async Task<ulong> OfferAsync(string name, byte[] data, byte[]? hash = null)
    {
        await _module.StartAsync(_session, Token);
        await ReceiveAsync(new SyncMessage
        {
            Offer = new FileOffer
            {
                TransferId = PhoneId,
                Name = name,
                Size = (ulong)data.Length,
                Sha256 = ByteString.CopyFrom(hash ?? SHA256.HashData(data)),
            },
        });
        Assert.Contains(_session.Sent, m => m.Answer is { Accept: true });
        return PhoneId;
    }

    private async Task<MemoryStream> UploadAsync(ulong id, byte[] data)
    {
        var wire = new MemoryStream();
        wire.Write(BulkFraming.Header(BulkDirection.Upload, id));
        await BulkFraming.SendAsync(wire, new MemoryStream(data), data.Length, _ => { }, TimeSpan.FromSeconds(5), Token);
        wire.Position = 0;
        return wire;
    }

    [Fact]
    public async Task TextFromThePhoneIsWrittenOnceAndNeverSentBack()
    {
        await _module.StartAsync(_session, Token);

        await ReceiveAsync(Text("from phone", 1));
        await ReceiveAsync(Text("from phone", 1)); // replayed

        Assert.Equal(["from phone"], _clipboard.Writes);
        Assert.DoesNotContain(_session.Sent, m => m.EventCase == SyncMessage.EventOneofCase.Clipboard);
    }

    [Fact]
    public async Task ALocalCopyIsSentOnce()
    {
        await _module.StartAsync(_session, Token);

        _clipboard.Copy("on the PC");
        _clipboard.Copy("on the PC");
        await ReceiveAsync(Text("on the PC", 1)); // the phone echoing it

        Assert.Single(_session.Sent, m => m.EventCase == SyncMessage.EventOneofCase.Clipboard);
        Assert.Empty(_clipboard.Writes);
    }

    [Fact]
    public async Task ADisabledClipboardDoesNothing()
    {
        await _module.StartAsync(_session, Token);
        await _module.SetEnabledAsync(clipboard: false, files: true);

        _clipboard.Copy("secret");
        await ReceiveAsync(Text("from phone", 1));

        Assert.Empty(_clipboard.Writes);
        Assert.DoesNotContain(_session.Sent, m => m.EventCase == SyncMessage.EventOneofCase.Clipboard);
    }

    [Fact]
    public async Task AnUploadIsVerifiedAndSavedInsideTheFolder()
    {
        var data = RandomNumberGenerator.GetBytes(200_000);
        var id = await OfferAsync("../../evil.bin", data);

        await _module.HandleBulkAsync(_session, await UploadAsync(id, data), Token);

        Assert.Equal(data, await File.ReadAllBytesAsync(Path.Combine(_folder.Path, "evil.bin"), Token));
        Assert.Single(Directory.GetFiles(_folder.Path));
        Assert.Contains(_session.Sent, m => m.Complete is { Ok: true });
    }

    [Fact]
    public async Task ADamagedUploadLeavesNothingBehind()
    {
        var data = new byte[5000];
        var id = await OfferAsync("a.bin", data, hash: new byte[32]);

        await _module.HandleBulkAsync(_session, await UploadAsync(id, data), Token);

        Assert.Empty(Directory.GetFiles(_folder.Path));
        Assert.Contains(_session.Sent, m => m.Complete is { Ok: false });
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task CancelOrDisconnectDeletesThePartFile(bool disconnect)
    {
        var data = new byte[100_000];
        var id = await OfferAsync("a.bin", data);
        var whole = (await UploadAsync(id, data)).ToArray();
        var wire = new HalfStream(whole[..70_000]);

        var receiving = _module.HandleBulkAsync(_session, wire, Token);
        await wire.Drained.Task.WaitAsync(TimeSpan.FromSeconds(5), Token);
        Assert.Single(Directory.GetFiles(_folder.Path, "*.part"));

        if (disconnect) await _module.StopAsync(_session, Token);
        else await ReceiveAsync(new SyncMessage { Cancel = new FileCancel { TransferId = id } });
        await receiving.WaitAsync(TimeSpan.FromSeconds(5), Token);

        Assert.Empty(Directory.GetFiles(_folder.Path));
        Assert.False(Assert.Single(_module.Transfers).IsActive);
    }

    [Fact]
    public async Task OffersAreRefusedWhileFilesAreOff()
    {
        await _module.StartAsync(_session, Token);
        await _module.SetEnabledAsync(clipboard: true, files: false);

        await ReceiveAsync(new SyncMessage
        {
            Offer = new FileOffer { TransferId = PhoneId, Name = "a", Sha256 = ByteString.CopyFrom(new byte[32]) },
        });

        Assert.Contains(_session.Sent, m => m.Answer is { Accept: false });
        Assert.Empty(_module.Transfers);
    }

    private sealed class FakeClipboard : IClipboard
    {
        private string? _text;

        public List<string> Writes { get; } = [];

        public event Action? Changed;

        public string? ReadText() => _text;

        // Like Windows, a write raises the change notification too.
        public void WriteText(string text)
        {
            Writes.Add(text);
            Copy(text);
        }

        public void Copy(string text)
        {
            _text = text;
            Changed?.Invoke();
        }
    }

    private sealed class FakeSession : IModuleSession
    {
        private readonly List<SyncMessage> _sent = [];

        public IReadOnlyList<SyncMessage> Sent
        {
            get
            {
                lock (_sent) return [.. _sent];
            }
        }

        public uint Id => 1;

        public string DeviceId => "phone";

        public CancellationToken Ended => CancellationToken.None;

        public ValueTask SendAsync(Envelope message, CancellationToken cancellationToken = default)
        {
            lock (_sent) _sent.Add(message.Sync);
            return ValueTask.CompletedTask;
        }

        public ValueTask SendDatagramAsync(
            StreamType streamType, byte streamId, DatagramFlags flags, ReadOnlySpan<byte> payload,
            Memory<byte> scratch, CancellationToken cancellationToken = default) => ValueTask.CompletedTask;
    }

    /// <summary>Delivers some bytes, then waits like a stalled connection until cancelled.</summary>
    private sealed class HalfStream(byte[] data) : MemoryStream(data)
    {
        public TaskCompletionSource Drained { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            if (Position < Length) return Read(buffer.Span);
            Drained.TrySetResult();
            await Task.Delay(Timeout.Infinite, cancellationToken);
            return 0;
        }
    }
}
