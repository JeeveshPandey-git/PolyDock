using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace PolyDock.Server.Transport;

public static class LocalAddresses
{
    /// <summary>Loopback, private and link-local ranges. Anything else is turned away.</summary>
    public static bool IsLocal(IPAddress address)
    {
        if (address.IsIPv4MappedToIPv6) address = address.MapToIPv4();
        if (IPAddress.IsLoopback(address)) return true;
        if (address.AddressFamily == AddressFamily.InterNetworkV6)
        {
            return address.IsIPv6LinkLocal || address.IsIPv6UniqueLocal;
        }

        var b = address.GetAddressBytes();
        return b[0] == 10
            || (b[0] == 172 && b[1] is >= 16 and <= 31)
            || (b[0] == 192 && b[1] == 168)
            || (b[0] == 169 && b[1] == 254)
            || (b[0] == 100 && b[1] is >= 64 and <= 127); // carrier-grade NAT, used by some campus networks
    }

    /// <summary>This PC's LAN IPv4 addresses, those on a network with a gateway first.</summary>
    public static IReadOnlyList<IPAddress> Lan()
    {
        var found = new List<(bool HasGateway, IPAddress Address)>();
        foreach (var adapter in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (adapter.OperationalStatus != OperationalStatus.Up
                || adapter.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel)
            {
                continue;
            }

            var properties = adapter.GetIPProperties();
            var hasGateway = properties.GatewayAddresses.Any(g => !g.Address.Equals(IPAddress.Any));
            foreach (var unicast in properties.UnicastAddresses)
            {
                var address = unicast.Address;
                if (address.AddressFamily != AddressFamily.InterNetwork || !IsLocal(address)) continue;
                if (address.GetAddressBytes()[0] is 127 or 169) continue;
                found.Add((hasGateway, address));
            }
        }

        return [.. found.OrderByDescending(f => f.HasGateway).Select(f => f.Address).Distinct().Take(4)];
    }
}
