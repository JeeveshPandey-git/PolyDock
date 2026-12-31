using System.Buffers;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules;

/// <summary>
/// Internal echo module, not one of the 13 features and without UI. It proves that
/// control messages and datagrams reach a module and can be answered.
/// The first byte of a datagram payload is 0 for a request and 1 for a reply.
/// </summary>
public sealed class DiagnosticModule : IFeatureModule
{
    public const string ModuleId = "diagnostic";
    private const byte Request = 0;
    private const byte Reply = 1;

    public string Id => ModuleId;

    public IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages { get; } =
        [Envelope.BodyOneofCase.Diagnostic];

    public IReadOnlyCollection<StreamType> Streams { get; } = [StreamType.Diagnostic];

    public ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken) =>
        ValueTask.FromResult(FeatureAvailability.Ready);

    public ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken) => ValueTask.CompletedTask;

    public ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken) => ValueTask.CompletedTask;

    public ValueTask OnControlAsync(IModuleSession session, Envelope message, CancellationToken cancellationToken)
    {
        if (message.Diagnostic.Reply) return ValueTask.CompletedTask;
        return session.SendAsync(
            new Envelope
            {
                RequestId = message.RequestId,
                Diagnostic = new DiagnosticEcho { Reply = true, Data = message.Diagnostic.Data },
            },
            cancellationToken);
    }

    public void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload)
    {
        if (payload.Length == 0 || payload[0] != Request) return;

        var reply = ArrayPool<byte>.Shared.Rent(payload.Length);
        var scratch = ArrayPool<byte>.Shared.Rent(DatagramHeader.MaxDatagramSize);
        payload.CopyTo(reply);
        reply[0] = Reply;

        // Sealing happens before this returns, so the plaintext copy is free straight away.
        var sending = session.SendDatagramAsync(
            StreamType.Diagnostic, header.StreamId, DatagramFlags.None,
            reply.AsSpan(0, payload.Length), scratch, session.Ended);
        ArrayPool<byte>.Shared.Return(reply);
        _ = ReturnWhenSentAsync(sending, scratch);
    }

    public ValueTask DisposeAsync() => ValueTask.CompletedTask;

    private static async Task ReturnWhenSentAsync(ValueTask sending, byte[] scratch)
    {
        try
        {
            await sending;
        }
        catch (OperationCanceledException)
        {
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(scratch);
        }
    }
}
