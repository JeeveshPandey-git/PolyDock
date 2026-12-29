using System.Security.Cryptography;

namespace PolyDock.Server.Tests;

public sealed class StorageTests : IDisposable
{
    private readonly TempFolder _folder = new();
    private readonly TestProtector _protector = new();

    public void Dispose() => _folder.Dispose();

    [Fact]
    public void Identity_is_created_once_and_reloaded()
    {
        using var first = ServerIdentity.LoadOrCreate(_folder.Path, _protector);
        using var second = ServerIdentity.LoadOrCreate(_folder.Path, _protector);

        Assert.Equal(first.ServerId, second.ServerId);
        Assert.Equal(first.Fingerprint, second.Fingerprint);
        Assert.True(second.Certificate.HasPrivateKey);
    }

    [Fact]
    public void Paired_devices_persist_and_keys_are_not_stored_in_the_clear()
    {
        var key = RandomNumberGenerator.GetBytes(32);
        new PairedDeviceStore(_folder.Path, _protector).Add("phone-1", "Pixel", key);

        var reloaded = new PairedDeviceStore(_folder.Path, _protector);

        Assert.True(reloaded.TryGetKey("phone-1", out var stored));
        Assert.Equal(key, stored);
        Assert.Equal("Pixel", Assert.Single(reloaded.List()).Name);
        Assert.DoesNotContain(Convert.ToBase64String(key), File.ReadAllText(Path.Combine(_folder.Path, "devices.json")));
    }

    [Fact]
    public void Removing_or_pairing_again_revokes_the_old_key()
    {
        var store = new PairedDeviceStore(_folder.Path, _protector);
        var revoked = new List<string>();
        store.KeyRevoked += revoked.Add;

        store.Add("phone-1", "Pixel", new byte[32]);
        Assert.Empty(revoked);
        store.Add("phone-1", "Pixel", new byte[32]);
        Assert.True(store.Remove("phone-1"));
        Assert.False(store.Remove("phone-1"));

        Assert.Equal(["phone-1", "phone-1"], revoked);
        Assert.False(store.TryGetKey("phone-1", out _));
    }

    [Fact]
    public void A_damaged_device_file_is_reported_not_silently_replaced()
    {
        File.WriteAllText(Path.Combine(_folder.Path, "devices.json"), "{ not json");

        Assert.Throws<InvalidDataException>(() => new PairedDeviceStore(_folder.Path, _protector));
    }

    [Fact]
    public void Settings_round_trip_and_bad_values_fall_back()
    {
        var store = new SettingsStore(_folder.Path);
        Assert.Equal(new ServerSettings(), store.Load());

        store.Save(new ServerSettings { UsbModeEnabled = true, TcpPort = 99999 });

        Assert.True(store.Load().UsbModeEnabled);
        Assert.Equal(ServerSettings.DefaultTcpPort, store.Load().TcpPort);
    }
}

public class VersionMismatchTests
{
    [Fact]
    public void Message_names_the_side_to_update()
    {
        Assert.StartsWith("Update PolyDock on your phone", new VersionMismatchInfo("0.1", 1, "0.2", 2).Message);
        Assert.StartsWith("Update PolyDock on this PC", new VersionMismatchInfo("0.3", 3, "0.2", 2).Message);
    }

    [Fact]
    public void Text_from_the_network_is_cleaned()
    {
        Assert.Equal("Pixel 9", PeerText.Clean("Pi\u0000xel\u202E 9\r\n", "x"));
        Assert.Equal("x", PeerText.Clean(" \t", "x"));
        Assert.Equal(64, PeerText.Clean(new string('a', 500), "x").Length);
        Assert.False(PeerText.IsValidDeviceId("../x"));
        Assert.False(PeerText.IsValidDeviceId(""));
    }
}

public sealed class KeyOwnershipTests : IDisposable
{
    private readonly TempFolder _folder = new();

    public void Dispose() => _folder.Dispose();

    private sealed class Passthrough : ISecretProtector
    {
        public byte[] Protect(byte[] data) => data;

        public byte[] Unprotect(byte[] data) => data;
    }

    [Fact]
    public void Wiping_a_callers_buffer_does_not_change_the_stored_key()
    {
        var store = new PairedDeviceStore(_folder.Path, new Passthrough());
        var key = Enumerable.Repeat((byte)7, 32).ToArray();
        store.Add("phone-1", "Pixel", key);

        Array.Clear(key);
        Assert.True(store.TryGetKey("phone-1", out var first));
        Array.Clear(first);
        Assert.True(store.TryGetKey("phone-1", out var second));

        Assert.Equal(Enumerable.Repeat((byte)7, 32).ToArray(), second);
    }
}
