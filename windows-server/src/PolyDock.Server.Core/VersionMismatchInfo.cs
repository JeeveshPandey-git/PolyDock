namespace PolyDock.Server;

/// <summary>A phone was refused because its protocolVersion differs from this PC's.</summary>
public sealed record VersionMismatchInfo(
    string PhoneVersionName, uint PhoneProtocolVersion, string PcVersionName, uint PcProtocolVersion)
{
    public string Message => PhoneProtocolVersion < PcProtocolVersion
        ? $"Update PolyDock on your phone. It runs {PhoneVersionName} (protocol {PhoneProtocolVersion}); this PC runs {PcVersionName} (protocol {PcProtocolVersion})."
        : $"Update PolyDock on this PC. It runs {PcVersionName} (protocol {PcProtocolVersion}); your phone runs {PhoneVersionName} (protocol {PhoneProtocolVersion}).";
}
