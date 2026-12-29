using System.Buffers.Text;
using System.Globalization;
using System.Net;

namespace PolyDock.Server.Protocol;

/// <summary>The text inside the pairing QR code (PROTOCOL.md section 3.1).</summary>
public sealed record PairingUri(
    int ProtocolVersion,
    string ServerId,
    IReadOnlyList<IPAddress> Addresses,
    int Port,
    byte[] CertificateFingerprint,
    byte[] Secret)
{
    private const string Prefix = "polydock://pair?";

    public override string ToString() => string.Create(
        CultureInfo.InvariantCulture,
        $"{Prefix}v={ProtocolVersion}&id={ServerId}&h={string.Join(',', Addresses)}&p={Port}&fp={Base64Url.EncodeToString(CertificateFingerprint)}&s={Base64Url.EncodeToString(Secret)}");

    public static bool TryParse(string text, out PairingUri? uri)
    {
        uri = null;
        if (!text.StartsWith(Prefix, StringComparison.Ordinal)) return false;

        var values = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var part in text[Prefix.Length..].Split('&'))
        {
            var split = part.IndexOf('=');
            if (split <= 0 || !values.TryAdd(part[..split], part[(split + 1)..])) return false;
        }

        if (!values.TryGetValue("v", out var v) || !int.TryParse(v, NumberStyles.None, CultureInfo.InvariantCulture, out var version)) return false;
        if (!values.TryGetValue("p", out var p) || !int.TryParse(p, NumberStyles.None, CultureInfo.InvariantCulture, out var port)) return false;
        if (port is < 1 or > 65535) return false;
        if (!values.TryGetValue("id", out var id) || id.Length == 0) return false;
        if (!values.TryGetValue("h", out var h) || !values.TryGetValue("fp", out var fp) || !values.TryGetValue("s", out var s)) return false;

        var addresses = new List<IPAddress>();
        foreach (var host in h.Split(',', StringSplitOptions.RemoveEmptyEntries))
        {
            if (!IPAddress.TryParse(host, out var address)) return false;
            addresses.Add(address);
        }

        if (!Base64Url.IsValid(fp) || !Base64Url.IsValid(s)) return false;
        var fingerprint = Base64Url.DecodeFromChars(fp);
        var secret = Base64Url.DecodeFromChars(s);
        if (fingerprint.Length != SessionAuth.FingerprintSize || secret.Length != PairingCrypto.QrSecretSize) return false;

        uri = new PairingUri(version, id, addresses, port, fingerprint, secret);
        return true;
    }
}
