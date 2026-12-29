using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;

namespace PolyDock.Server;

/// <summary>
/// This PC's permanent ID and self-signed ECDSA P-256 certificate. Phones pin the
/// certificate, so replacing it unpairs every phone.
/// </summary>
public sealed class ServerIdentity : IDisposable
{
    private const string FileName = "identity.json";

    private ServerIdentity(string serverId, X509Certificate2 certificate)
    {
        ServerId = serverId;
        Certificate = certificate;
        Fingerprint = SHA256.HashData(certificate.RawData);
    }

    public string ServerId { get; }

    public X509Certificate2 Certificate { get; }

    /// <summary>SHA-256 of the DER certificate.</summary>
    public byte[] Fingerprint { get; }

    private sealed record Stored(string ServerId, byte[] ProtectedPfx);

    public static ServerIdentity LoadOrCreate(string directory, ISecretProtector protector, TimeProvider? time = null)
    {
        var path = Path.Combine(directory, FileName);
        var stored = JsonFile.Read<Stored>(path);
        if (stored is null)
        {
            var now = (time ?? TimeProvider.System).GetUtcNow();
            stored = new Stored(Guid.NewGuid().ToString("N"), protector.Protect(CreatePfx(now)));
            JsonFile.Write(path, stored);
        }

        // Default key storage on purpose: Windows TLS (SChannel) cannot use an ephemeral key.
        var certificate = X509CertificateLoader.LoadPkcs12(protector.Unprotect(stored.ProtectedPfx), password: null);
        return new ServerIdentity(stored.ServerId, certificate);
    }

    private static byte[] CreatePfx(DateTimeOffset now)
    {
        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var request = new CertificateRequest("CN=PolyDock", key, HashAlgorithmName.SHA256);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, critical: true));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, critical: true));
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            [new Oid("1.3.6.1.5.5.7.3.1")], critical: false)); // TLS server
        using var certificate = request.CreateSelfSigned(now.AddDays(-1), now.AddYears(20));
        return certificate.Export(X509ContentType.Pkcs12);
    }

    public void Dispose() => Certificate.Dispose();
}
