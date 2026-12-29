namespace PolyDock.Server;

/// <summary>Encrypts secrets before they are written to disk. DPAPI in the Windows app.</summary>
public interface ISecretProtector
{
    byte[] Protect(byte[] data);

    byte[] Unprotect(byte[] data);
}
