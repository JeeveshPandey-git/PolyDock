using System.Globalization;

namespace PolyDock.Server.Transport;

/// <summary>The DNS-SD TXT record (PROTOCOL.md section 2).</summary>
public static class DiscoveryRecords
{
    public const string ServerIdKey = "id";
    public const string ProtocolVersionKey = "pv";
    public const string VersionNameKey = "ver";
    public const string UdpPortKey = "udp";

    public static (string[] Keys, string[] Values) Txt(
        string serverId, byte protocolVersion, string versionName, int udpPort)
    {
        ArgumentOutOfRangeException.ThrowIfLessThan(udpPort, 1);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(udpPort, ushort.MaxValue);
        return (
            [ServerIdKey, ProtocolVersionKey, VersionNameKey, UdpPortKey],
            [
                serverId,
                protocolVersion.ToString(CultureInfo.InvariantCulture),
                versionName,
                udpPort.ToString(CultureInfo.InvariantCulture),
            ]);
    }
}
