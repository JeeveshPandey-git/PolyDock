using System.Net;

namespace PolyDock.Server.Transport;

public sealed record ServerOptions
{
    /// <summary>IPv6Any listens on IPv4 and IPv6.</summary>
    public IPAddress BindAddress { get; init; } = IPAddress.IPv6Any;

    /// <summary>0 picks a free port (tests).</summary>
    public int TcpPort { get; init; } = ServerSettings.DefaultTcpPort;

    public int UdpPort { get; init; } = ServerSettings.DefaultUdpPort;

    /// <summary>Time to finish TLS, Hello and Auth.</summary>
    public TimeSpan HandshakeTimeout { get; init; } = TimeSpan.FromSeconds(5);

    /// <summary>A CONTROL connection ends when no Ping arrives for this long.</summary>
    public TimeSpan PingTimeout { get; init; } = TimeSpan.FromSeconds(6);

    public TimeSpan KeepaliveInterval { get; init; } = TimeSpan.FromSeconds(1);

    /// <summary>Connections that have not yet authenticated.</summary>
    public int MaxPendingConnections { get; init; } = 16;

    /// <summary>The same, for any one address.</summary>
    public int MaxPendingPerAddress { get; init; } = 4;

    public byte ProtocolVersion { get; init; } = AppVersion.ProtocolVersion;

    public string VersionName { get; init; } = AppVersion.VersionName;

    public string Codename { get; init; } = AppVersion.Codename;
}
