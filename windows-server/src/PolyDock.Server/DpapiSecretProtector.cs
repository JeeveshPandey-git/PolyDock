using System.Security.Cryptography;

namespace PolyDock.Server;

/// <summary>Windows DPAPI: only this Windows user account can read the secrets back.</summary>
public sealed class DpapiSecretProtector : ISecretProtector
{
    public byte[] Protect(byte[] data) => ProtectedData.Protect(data, null, DataProtectionScope.CurrentUser);

    public byte[] Unprotect(byte[] data) => ProtectedData.Unprotect(data, null, DataProtectionScope.CurrentUser);
}
