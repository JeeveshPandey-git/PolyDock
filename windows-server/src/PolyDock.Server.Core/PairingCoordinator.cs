using System.Globalization;
using System.Security.Cryptography;
using PolyDock.Server.Protocol;

namespace PolyDock.Server;

/// <summary>One opening of the pairing screen. Compared by reference.</summary>
public sealed class PairingOffer
{
    internal PairingOffer(string pin, byte[] qrSecret, DateTimeOffset expiresAt)
    {
        Pin = pin;
        QrSecret = qrSecret;
        ExpiresAt = expiresAt;
    }

    public string Pin { get; }

    public byte[] QrSecret { get; }

    public DateTimeOffset ExpiresAt { get; }

    internal int PinAttempts { get; set; }
}

/// <summary>
/// Pairing is possible only while the user has the pairing screen open: 120 seconds,
/// one successful pairing, three PIN attempts. Thread safe.
/// </summary>
public sealed class PairingCoordinator(TimeProvider? time = null)
{
    public const int MaxPinAttempts = 3;
    public static readonly TimeSpan Lifetime = TimeSpan.FromSeconds(120);

    private readonly TimeProvider _time = time ?? TimeProvider.System;
    private readonly Lock _lock = new();
    private PairingOffer? _offer;

    /// <summary>Opened, closed, used or a PIN attempt was made.</summary>
    public event Action? Changed;

    /// <summary>Null when pairing is closed or the offer expired.</summary>
    public PairingOffer? Current
    {
        get
        {
            lock (_lock) return IsLive(_offer) ? _offer : null;
        }
    }

    public int PinAttemptsLeft
    {
        get
        {
            lock (_lock) return IsLive(_offer) ? MaxPinAttempts - _offer!.PinAttempts : 0;
        }
    }

    public PairingOffer Open()
    {
        var offer = new PairingOffer(
            RandomNumberGenerator.GetInt32(0, 1_000_000).ToString("D6", CultureInfo.InvariantCulture),
            RandomNumberGenerator.GetBytes(PairingCrypto.QrSecretSize),
            _time.GetUtcNow() + Lifetime);
        lock (_lock) _offer = offer;
        Changed?.Invoke();
        return offer;
    }

    public void Close()
    {
        lock (_lock)
        {
            if (_offer is null) return;
            _offer = null;
        }

        Changed?.Invoke();
    }

    /// <summary>
    /// Call before starting a PIN exchange. The attempt is spent up front, so abandoned
    /// and parallel exchanges cannot buy extra guesses.
    /// </summary>
    public bool TryReservePinAttempt(PairingOffer offer)
    {
        lock (_lock)
        {
            if (!ReferenceEquals(offer, _offer) || !IsLive(offer) || offer.PinAttempts >= MaxPinAttempts) return false;
            offer.PinAttempts++;
        }

        Changed?.Invoke();
        return true;
    }

    /// <summary>Uses up the offer. True for exactly one caller.</summary>
    public bool TryComplete(PairingOffer offer)
    {
        lock (_lock)
        {
            if (!ReferenceEquals(offer, _offer) || !IsLive(offer)) return false;
            _offer = null;
        }

        Changed?.Invoke();
        return true;
    }

    private bool IsLive(PairingOffer? offer) => offer is not null && _time.GetUtcNow() < offer.ExpiresAt;
}
