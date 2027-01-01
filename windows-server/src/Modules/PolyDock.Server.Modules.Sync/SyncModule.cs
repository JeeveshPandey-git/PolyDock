using System.Security.Cryptography;
using System.Text;
using Google.Protobuf;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules.Sync;

public enum TransferState
{
    /// <summary>Waiting for the other side to accept.</summary>
    Offered,
    Transferring,
    Completed,
    Failed,
    Cancelled,
}

public sealed record TransferSnapshot(
    ulong Id, uint SessionId, bool Incoming, string Name, long Size, long Done,
    TransferState State, string? Reason, string? Path)
{
    public bool IsActive => State is TransferState.Offered or TransferState.Transferring;
}

/// <summary>
/// Shared clipboard and file transfer (PROTOCOL.md section 10). Files from a paired phone
/// are accepted while file transfer is on, written to a temporary file and moved into the
/// receive folder only after the SHA-256 matches. Thread safe.
/// </summary>
public sealed class SyncModule : IBulkModule
{
    public const string ModuleId = "sync";
    public const long MaxFileSize = 4L * 1024 * 1024 * 1024;

    private const int MaxActivePerSession = 16;
    private const int MaxHistory = 30;
    private const string PartPrefix = ".polydock-";

    private sealed class Client(IModuleSession session)
    {
        public IModuleSession Session { get; } = session;

        public ulong LastClipboardSequence;
    }

    private sealed class Transfer(IModuleSession session, ulong id, bool incoming, string name, long size, byte[] hash)
    {
        public IModuleSession Session { get; } = session;
        public ulong Id { get; } = id;
        public bool Incoming { get; } = incoming;
        public string Name { get; } = name;
        public long Size { get; } = size;
        public byte[] Hash { get; } = hash;

        /// <summary>The source file when sending; the saved file once received.</summary>
        public string? Path;

        public long Done;
        public TransferState State;
        public string? Reason;
        public bool Attached;

        public CancellationTokenSource Stop { get; } = new();

        /// <summary>Completes when the BULK handler has cleaned up.</summary>
        public TaskCompletionSource Finished { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public bool IsActive => State is TransferState.Offered or TransferState.Transferring;

        public TransferSnapshot Snapshot() =>
            new(Id, Session.Id, Incoming, Name, Size, Done, State, Reason, Path);
    }

    private readonly IClipboard _clipboard;
    private readonly TimeSpan _offerTimeout;
    private readonly TimeSpan _idleTimeout;
    private readonly ClipboardGuard _guard = new();
    private readonly Lock _lock = new();
    private readonly Dictionary<uint, Client> _clients = [];
    private readonly List<Transfer> _transfers = [];
    private ILog _log = NullLog.Instance;
    private ulong _clipboardSequence;
    private ulong _nextId = (ulong)RandomNumberGenerator.GetInt32(1, int.MaxValue) << 1;
    private long _lastRaised;
    private volatile bool _clipboardEnabled;
    private volatile bool _filesEnabled;
    private volatile string _receiveFolder;

    public SyncModule(
        IClipboard clipboard,
        string receiveFolder,
        bool clipboardEnabled = true,
        bool filesEnabled = true,
        TimeSpan? offerTimeout = null,
        TimeSpan? idleTimeout = null)
    {
        _clipboard = clipboard;
        _receiveFolder = receiveFolder;
        _clipboardEnabled = clipboardEnabled;
        _filesEnabled = filesEnabled;
        _offerTimeout = offerTimeout ?? TimeSpan.FromMinutes(2);
        _idleTimeout = idleTimeout ?? TimeSpan.FromSeconds(30);
        _clipboard.Changed += OnClipboardChanged;
    }

    public string Id => ModuleId;

    public IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages { get; } = [Envelope.BodyOneofCase.Sync];

    public IReadOnlyCollection<StreamType> Streams { get; } = [];

    /// <summary>Raised on any thread, at most a few times a second while bytes move.</summary>
    public event Action? TransfersChanged;

    public IReadOnlyList<TransferSnapshot> Transfers
    {
        get
        {
            lock (_lock) return [.. _transfers.Select(t => t.Snapshot())];
        }
    }

    public string ReceiveFolder
    {
        get => _receiveFolder;
        set => _receiveFolder = value;
    }

    public ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken)
    {
        _log = context.Log;
        DeleteStaleParts();
        return ValueTask.FromResult(FeatureAvailability.Ready);
    }

    public ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        lock (_lock) _clients[session.Id] = new Client(session);
        return session.SendAsync(State(), cancellationToken);
    }

    public async ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken)
    {
        List<Transfer> active;
        lock (_lock)
        {
            _clients.Remove(session.Id);
            active = [.. _transfers.Where(t => t.Session.Id == session.Id && t.IsActive)];
        }

        foreach (var transfer in active) Finish(transfer, TransferState.Failed, "Disconnected.");
        await WaitForCleanupAsync(active);
    }

    public async ValueTask OnControlAsync(
        IModuleSession session, Envelope message, CancellationToken cancellationToken)
    {
        var sync = message.Sync;
        switch (sync.EventCase)
        {
            case SyncMessage.EventOneofCase.Clipboard:
                OnRemoteClipboard(session, sync.Clipboard);
                break;

            case SyncMessage.EventOneofCase.Offer:
                await OnOfferAsync(session, sync.Offer, cancellationToken);
                break;

            case SyncMessage.EventOneofCase.Answer:
                var answered = Find(session, sync.Answer.TransferId, incoming: false);
                if (answered is null) break;
                if (!sync.Answer.Accept)
                {
                    Finish(answered, TransferState.Cancelled, "Declined on the phone.");
                    break;
                }

                lock (_lock)
                {
                    if (answered.State != TransferState.Offered) break;
                    answered.State = TransferState.Transferring;
                }

                Raise(true);
                _ = WatchAttachAsync(answered);
                break;

            case SyncMessage.EventOneofCase.Progress:
                if (Find(session, sync.Progress.TransferId, incoming: false) is { } sending)
                {
                    Progress(sending, (long)Math.Min(sync.Progress.BytesReceived, (ulong)sending.Size));
                }

                break;

            case SyncMessage.EventOneofCase.Complete:
                if (Find(session, sync.Complete.TransferId, incoming: false) is { } sent)
                {
                    if (sync.Complete.Ok) Finish(sent, TransferState.Completed, null);
                    else Finish(sent, TransferState.Failed, PeerReason(sync.Complete.Reason));
                }

                break;

            case SyncMessage.EventOneofCase.Cancel:
                // The phone names its own transfers with odd IDs, ours with even ones.
                var id = sync.Cancel.TransferId;
                if (Find(session, id, incoming: (id & 1) == 1) is { } cancelled)
                {
                    Finish(cancelled, TransferState.Cancelled, "Cancelled on the phone.");
                }

                break;
        }
    }

    public void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload)
    {
    }

    /// <summary>Turning clipboard sync off also stops incoming text.</summary>
    public async Task SetEnabledAsync(bool clipboard, bool files)
    {
        _clipboardEnabled = clipboard;
        _filesEnabled = files;
        List<Transfer> active = [];
        List<IModuleSession> sessions;
        lock (_lock)
        {
            if (!files) active = [.. _transfers.Where(t => t.IsActive)];
            sessions = [.. _clients.Values.Select(c => c.Session)];
        }

        foreach (var transfer in active) await CancelAsync(transfer.Id, transfer.Session.Id);
        foreach (var session in sessions) await SendAsync(session, State());
    }

    /// <summary>Sends the PC clipboard now, even if it was already synced.</summary>
    public async Task<bool> SendClipboardAsync()
    {
        if (!_clipboardEnabled || _clipboard.ReadText() is not { Length: > 0 } text) return false;
        _guard.Changed(text);
        return await BroadcastClipboardAsync(text);
    }

    /// <summary>Offers a file to every connected phone and returns how many were asked.</summary>
    /// <exception cref="IOException">The file cannot be read or is too large.</exception>
    public async Task<int> SendFileAsync(string path)
    {
        if (!_filesEnabled) return 0;
        var info = new FileInfo(path);
        if (info.Length > MaxFileSize) throw new IOException("Files over 4 GB cannot be sent.");
        byte[] hash;
        await using (var file = File.OpenRead(path)) hash = await SHA256.HashDataAsync(file);

        var name = FileNames.Sanitize(info.Name);
        var offered = new List<Transfer>();
        lock (_lock)
        {
            foreach (var client in _clients.Values)
            {
                _nextId += 2;
                var transfer = new Transfer(client.Session, _nextId, false, name, info.Length, hash) { Path = path };
                Add(transfer);
                offered.Add(transfer);
            }
        }

        Raise(true);
        foreach (var transfer in offered)
        {
            await SendAsync(transfer.Session, Wrap(new SyncMessage
            {
                Offer = new FileOffer
                {
                    TransferId = transfer.Id,
                    Name = name,
                    Size = (ulong)transfer.Size,
                    MimeType = "application/octet-stream",
                    Sha256 = ByteString.CopyFrom(hash),
                },
            }));
            _ = WatchOfferAsync(transfer);
        }

        return offered.Count;
    }

    public async Task CancelAsync(ulong id, uint sessionId)
    {
        Transfer? transfer;
        lock (_lock) transfer = _transfers.Find(t => t.Id == id && t.Session.Id == sessionId);
        if (transfer is null || !Finish(transfer, TransferState.Cancelled, "Cancelled.")) return;
        await SendAsync(transfer.Session, Wrap(new SyncMessage
        {
            Cancel = new FileCancel { TransferId = id, Reason = "Cancelled on the PC." },
        }));
    }

    public async Task HandleBulkAsync(IModuleSession session, Stream stream, CancellationToken cancellationToken)
    {
        BulkDirection direction;
        ulong id;
        using (var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken))
        {
            limit.CancelAfter(_idleTimeout);
            (direction, id) = await BulkFraming.ReadHeaderAsync(stream, limit.Token);
        }

        var incoming = direction == BulkDirection.Upload;
        Transfer? transfer;
        lock (_lock)
        {
            transfer = _transfers.Find(t => t.Session.Id == session.Id && t.Id == id && t.Incoming == incoming);
            if (transfer is null || !transfer.IsActive || transfer.Attached) return;
            // A download can overtake the FileAnswer on CONTROL; opening it accepts the offer.
            transfer.State = TransferState.Transferring;
            transfer.Attached = true;
        }

        using var linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken, transfer.Stop.Token);
        try
        {
            if (incoming) await ReceiveAsync(transfer, stream, linked.Token);
            else await SendBytesAsync(transfer, stream, linked.Token);
        }
        finally
        {
            transfer.Finished.TrySetResult();
        }
    }

    public async ValueTask DisposeAsync()
    {
        _clipboard.Changed -= OnClipboardChanged;
        List<Transfer> active;
        lock (_lock)
        {
            active = [.. _transfers.Where(t => t.IsActive)];
            _clients.Clear();
        }

        foreach (var transfer in active) Finish(transfer, TransferState.Failed, "PolyDock is closing.");
        await WaitForCleanupAsync(active);
    }

    // ---- Clipboard ----

    private void OnClipboardChanged()
    {
        if (!_clipboardEnabled) return;
        lock (_lock)
        {
            if (_clients.Count == 0) return;
        }

        // The guard swallows the change our own write causes, which would otherwise loop.
        if (_clipboard.ReadText() is not { Length: > 0 } text || !_guard.Changed(text)) return;
        _ = BroadcastClipboardAsync(text);
    }

    private async Task<bool> BroadcastClipboardAsync(string text)
    {
        if (Encoding.UTF8.GetByteCount(text) > ClipboardGuard.MaxBytes) return false;
        List<IModuleSession> sessions;
        ulong sequence;
        lock (_lock)
        {
            sessions = [.. _clients.Values.Select(c => c.Session)];
            sequence = ++_clipboardSequence;
        }

        var message = Wrap(new SyncMessage
        {
            Clipboard = new ClipboardText
            {
                Text = text,
                Sequence = sequence,
                Sha256 = ByteString.CopyFrom(ClipboardGuard.Hash(text)),
            },
        });
        foreach (var session in sessions) await SendAsync(session, message);
        return sessions.Count > 0;
    }

    private void OnRemoteClipboard(IModuleSession session, ClipboardText message)
    {
        if (!_clipboardEnabled) return;
        var text = message.Text;
        if (text.Length == 0 || Encoding.UTF8.GetByteCount(text) > ClipboardGuard.MaxBytes) return;
        if (!message.Sha256.Span.SequenceEqual(ClipboardGuard.Hash(text))) return;

        lock (_lock)
        {
            if (!_clients.TryGetValue(session.Id, out var client)) return;
            if (message.Sequence <= client.LastClipboardSequence) return;
            client.LastClipboardSequence = message.Sequence;
        }

        if (_guard.Changed(text)) _clipboard.WriteText(text);
    }

    // ---- Files ----

    private async Task OnOfferAsync(IModuleSession session, FileOffer offer, CancellationToken cancellationToken)
    {
        string? refusal = null;
        Transfer? transfer = null;
        lock (_lock)
        {
            if (!_clients.ContainsKey(session.Id)) return;
            if (!_filesEnabled) refusal = "File transfer is off on the PC.";
            else if ((offer.TransferId & 1) == 0 || offer.Sha256.Length != 32
                || _transfers.Any(t => t.Session.Id == session.Id && t.Id == offer.TransferId))
            {
                refusal = "Bad offer.";
            }
            else if (offer.Size > MaxFileSize) refusal = "Files over 4 GB are not accepted.";
            else if (_transfers.Count(t => t.Session.Id == session.Id && t.IsActive) >= MaxActivePerSession)
            {
                refusal = "Too many transfers at once.";
            }
            else
            {
                transfer = new Transfer(
                    session, offer.TransferId, true, FileNames.Sanitize(offer.Name),
                    (long)offer.Size, offer.Sha256.ToByteArray())
                {
                    State = TransferState.Transferring,
                };
                Add(transfer);
            }
        }

        await session.SendAsync(
            Wrap(new SyncMessage
            {
                Answer = new FileAnswer
                {
                    TransferId = offer.TransferId,
                    Accept = transfer is not null,
                    Reason = refusal ?? "",
                },
            }),
            cancellationToken);

        if (transfer is null) return;
        Raise(true);
        _ = WatchAttachAsync(transfer);
    }

    private async Task ReceiveAsync(Transfer transfer, Stream stream, CancellationToken cancellationToken)
    {
        string? part = null;
        try
        {
            var folder = _receiveFolder;
            Directory.CreateDirectory(folder);
            part = Path.Combine(folder, $"{PartPrefix}{Guid.NewGuid():N}.part");
            byte[] hash;
            await using (var file = new FileStream(part, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                var reported = Environment.TickCount64;
                var sends = Task.CompletedTask;
                hash = await BulkFraming.ReceiveAsync(
                    stream, file, transfer.Size,
                    done =>
                    {
                        Progress(transfer, done);
                        if (Environment.TickCount64 - reported < 500 || !sends.IsCompleted) return;
                        reported = Environment.TickCount64;
                        sends = SendAsync(transfer.Session, Wrap(new SyncMessage
                        {
                            Progress = new FileProgress { TransferId = transfer.Id, BytesReceived = (ulong)done },
                        }));
                    },
                    _idleTimeout, cancellationToken);
            }

            if (!CryptographicOperations.FixedTimeEquals(hash, transfer.Hash))
            {
                throw new InvalidDataException("The file arrived damaged.");
            }

            cancellationToken.ThrowIfCancellationRequested();
            var saved = MoveIntoPlace(part, folder, transfer.Name);
            lock (_lock) transfer.Path = saved;
            if (Finish(transfer, TransferState.Completed, null)) await CompleteAsync(transfer, true, "");
        }
        catch (Exception exception) when (exception is IOException or InvalidDataException
            or UnauthorizedAccessException or OperationCanceledException)
        {
            var reason = exception switch
            {
                InvalidDataException => exception.Message,
                OperationCanceledException => "The transfer stalled.",
                _ => "The PC could not save the file.",
            };
            // False when someone cancelled: they have already been told.
            if (Finish(transfer, TransferState.Failed, reason)) await CompleteAsync(transfer, false, reason);
        }
        finally
        {
            if (part is not null) Delete(part);
        }
    }

    private async Task SendBytesAsync(Transfer transfer, Stream stream, CancellationToken cancellationToken)
    {
        try
        {
            await using (var file = File.OpenRead(transfer.Path!))
            {
                await BulkFraming.SendAsync(
                    stream, file, transfer.Size, done => Progress(transfer, done), _idleTimeout, cancellationToken);
            }

            // The phone closes once it has everything; closing first could cut off the tail.
            using var limit = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
            limit.CancelAfter(_idleTimeout);
            await stream.ReadAtLeastAsync(new byte[1], 1, throwOnEndOfStream: false, limit.Token);
            _ = WatchCompleteAsync(transfer);
        }
        catch (Exception exception) when (exception is IOException or InvalidDataException
            or UnauthorizedAccessException or OperationCanceledException)
        {
            // The phone's FileComplete may already have arrived; Finish then does nothing.
            if (Finish(transfer, TransferState.Failed, "The transfer stopped."))
            {
                await SendAsync(transfer.Session, Wrap(new SyncMessage
                {
                    Cancel = new FileCancel { TransferId = transfer.Id, Reason = "The PC could not send the file." },
                }));
            }
        }
    }

    private static string MoveIntoPlace(string part, string folder, string name)
    {
        var stem = Path.GetFileNameWithoutExtension(name);
        var extension = Path.GetExtension(name);
        for (var n = 0; n < 1000; n++)
        {
            var target = Path.Combine(folder, n == 0 ? name : $"{stem} ({n}){extension}");
            if (File.Exists(target) || Directory.Exists(target)) continue;
            try
            {
                File.Move(part, target, overwrite: false);
                return target;
            }
            catch (IOException) when (File.Exists(target))
            {
                // Another transfer took the name first.
            }
        }

        throw new IOException("No free file name.");
    }

    private void DeleteStaleParts()
    {
        try
        {
            if (!Directory.Exists(_receiveFolder)) return;
            foreach (var part in Directory.EnumerateFiles(_receiveFolder, $"{PartPrefix}*.part")) Delete(part);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
        }
    }

    private void Delete(string path)
    {
        try
        {
            File.Delete(path);
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            _log.Warn("A temporary file could not be deleted.");
        }
    }

    // ---- Bookkeeping ----

    private async Task WatchOfferAsync(Transfer transfer)
    {
        if (await ElapsedAsync(transfer, _offerTimeout)) return;
        lock (_lock)
        {
            if (transfer.State != TransferState.Offered) return;
        }

        await CancelAsync(transfer.Id, transfer.Session.Id);
    }

    private async Task WatchAttachAsync(Transfer transfer)
    {
        if (await ElapsedAsync(transfer, _idleTimeout)) return;
        lock (_lock)
        {
            if (transfer.Attached) return;
        }

        await CancelAsync(transfer.Id, transfer.Session.Id);
    }

    private async Task WatchCompleteAsync(Transfer transfer)
    {
        if (await ElapsedAsync(transfer, _idleTimeout * 2)) return;
        Finish(transfer, TransferState.Failed, "The phone did not confirm the file.");
    }

    /// <summary>True when the transfer was stopped before the time was up.</summary>
    private static async Task<bool> ElapsedAsync(Transfer transfer, TimeSpan time)
    {
        try
        {
            await Task.Delay(time, transfer.Stop.Token);
            return false;
        }
        catch (OperationCanceledException)
        {
            return true;
        }
    }

    private static async Task WaitForCleanupAsync(IEnumerable<Transfer> transfers)
    {
        var running = transfers.Where(t => t.Attached).Select(t => t.Finished.Task).ToList();
        try
        {
            await Task.WhenAll(running).WaitAsync(TimeSpan.FromSeconds(2));
        }
        catch (TimeoutException)
        {
        }
    }

    // Called with the lock held.
    private void Add(Transfer transfer)
    {
        _transfers.Insert(0, transfer);
        for (var i = _transfers.Count - 1; i >= 0 && _transfers.Count > MaxHistory; i--)
        {
            if (!_transfers[i].IsActive) _transfers.RemoveAt(i);
        }
    }

    private Transfer? Find(IModuleSession session, ulong id, bool incoming)
    {
        lock (_lock)
        {
            return _transfers.Find(t => t.Session.Id == session.Id && t.Id == id && t.Incoming == incoming);
        }
    }

    private void Progress(Transfer transfer, long done)
    {
        lock (_lock)
        {
            if (done <= transfer.Done) return;
            transfer.Done = done;
        }

        Raise(false);
    }

    /// <summary>False if it had already ended.</summary>
    private bool Finish(Transfer transfer, TransferState state, string? reason)
    {
        lock (_lock)
        {
            if (!transfer.IsActive) return false;
            transfer.State = state;
            transfer.Reason = reason;
            if (state == TransferState.Completed) transfer.Done = transfer.Size;
        }

        // A completed transfer's BULK handler ends by itself.
        if (state != TransferState.Completed) transfer.Stop.Cancel();
        Raise(true);
        return true;
    }

    private void Raise(bool always)
    {
        var now = Environment.TickCount64;
        if (!always && now - Interlocked.Read(ref _lastRaised) < 250) return;
        Interlocked.Exchange(ref _lastRaised, now);
        TransfersChanged?.Invoke();
    }

    private static string PeerReason(string reason) => reason.Length switch
    {
        0 => "The phone could not save the file.",
        > 120 => reason[..120],
        _ => reason,
    };

    private Task CompleteAsync(Transfer transfer, bool ok, string reason) =>
        SendAsync(transfer.Session, Wrap(new SyncMessage
        {
            Complete = new FileComplete { TransferId = transfer.Id, Ok = ok, Reason = reason },
        }));

    private static async Task SendAsync(IModuleSession session, Envelope message)
    {
        try
        {
            await session.SendAsync(message, session.Ended);
        }
        catch (OperationCanceledException)
        {
        }
    }

    private static Envelope Wrap(SyncMessage message) => new() { Sync = message };

    private Envelope State() => Wrap(new SyncMessage
    {
        State = new SyncState
        {
            ClipboardEnabled = _clipboardEnabled,
            FilesEnabled = _filesEnabled,
            Capabilities = (uint)(SyncCapability.Clipboard | SyncCapability.Files),
        },
    });
}
