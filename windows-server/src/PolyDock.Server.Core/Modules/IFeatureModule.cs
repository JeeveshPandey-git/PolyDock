using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server.Modules;

/// <summary>Whether this side can run a feature, and if not, why.</summary>
public sealed record FeatureAvailability(FeatureState State, string? Reason = null, string? SetupGuideId = null)
{
    public static FeatureAvailability Ready { get; } = new(FeatureState.Ready);

    public static FeatureAvailability Unavailable(string reason, string? setupGuideId = null) =>
        new(FeatureState.Unavailable, reason, setupGuideId);

    public bool CanRun => State is FeatureState.Ready or FeatureState.Degraded;
}

/// <summary>One connected phone, as a module sees it. Modules never see sockets.</summary>
public interface IModuleSession
{
    uint Id { get; }

    string DeviceId { get; }

    /// <summary>Cancelled when the session is over.</summary>
    CancellationToken Ended { get; }

    /// <summary>
    /// Sends a control message. Thread safe. A broken connection ends the session
    /// instead of throwing.
    /// </summary>
    ValueTask SendAsync(Envelope message, CancellationToken cancellationToken = default);

    /// <summary>
    /// Seals into <paramref name="scratch"/> and sends. Do not reuse the scratch buffer
    /// until the returned task has completed.
    /// </summary>
    ValueTask SendDatagramAsync(
        StreamType streamType,
        byte streamId,
        DatagramFlags flags,
        ReadOnlySpan<byte> payload,
        Memory<byte> scratch,
        CancellationToken cancellationToken = default);
}

/// <summary>What a module is given once, at initialisation.</summary>
public sealed record ModuleContext(ILog Log);

/// <summary>
/// A module that also moves bytes over BULK connections. Only one module may implement it.
/// </summary>
public interface IBulkModule : IFeatureModule
{
    /// <summary>
    /// Owns one authenticated BULK connection until it returns; the connection then closes.
    /// </summary>
    Task HandleBulkAsync(IModuleSession session, Stream stream, CancellationToken cancellationToken);
}

/// <summary>
/// One feature. The host calls <see cref="InitAsync"/> once, then <see cref="StartAsync"/>
/// and <see cref="StopAsync"/> around each phone session, and disposes the module at
/// shutdown. Several phones may be connected, and datagrams arrive on network threads,
/// so implementations must be thread safe.
/// <para>
/// An exception from any of these calls disables this module only. Handlers must return
/// quickly: the control connection is read one message at a time.
/// </para>
/// </summary>
public interface IFeatureModule : IAsyncDisposable
{
    /// <summary>Stable and identical on both platforms, for example "input".</summary>
    string Id { get; }

    /// <summary>
    /// The control messages this module handles. StreamControl is not listed: it is
    /// routed by its stream type to the module that claims that stream.
    /// </summary>
    IReadOnlyCollection<Envelope.BodyOneofCase> ControlMessages { get; }

    /// <summary>The datagram stream types this module handles.</summary>
    IReadOnlyCollection<StreamType> Streams { get; }

    /// <summary>Checks drivers and the OS version. A missing driver is Unavailable, not an exception.</summary>
    ValueTask<FeatureAvailability> InitAsync(ModuleContext context, CancellationToken cancellationToken);

    ValueTask StartAsync(IModuleSession session, CancellationToken cancellationToken);

    /// <summary>Releases everything held for this session. Called once per successful start.</summary>
    ValueTask StopAsync(IModuleSession session, CancellationToken cancellationToken);

    ValueTask OnControlAsync(IModuleSession session, Envelope message, CancellationToken cancellationToken);

    /// <summary>The payload is valid only during the call. Do not allocate per packet.</summary>
    void OnDatagram(IModuleSession session, in DatagramHeader header, ReadOnlySpan<byte> payload);

    /// <summary>What the phone says it can do for this feature.</summary>
    void OnPeerStatus(IModuleSession session, FeatureAvailability status)
    {
    }
}
