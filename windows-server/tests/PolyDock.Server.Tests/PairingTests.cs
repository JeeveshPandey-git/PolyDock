using System.Security.Cryptography;

namespace PolyDock.Server.Tests;

public class JPakeExchangeTests
{
    private static readonly byte[] ClientNonce = RandomNumberGenerator.GetBytes(32);
    private static readonly byte[] ServerNonce = RandomNumberGenerator.GetBytes(32);
    private static readonly byte[] Fingerprint = RandomNumberGenerator.GetBytes(32);

    private static (JPakeExchange Phone, JPakeExchange Pc) Run(string phonePin, string pcPin)
    {
        var phone = new JPakeExchange(isPhone: true, "phone-1", "server-1", phonePin);
        var pc = new JPakeExchange(isPhone: false, "phone-1", "server-1", pcPin);
        var phone1 = phone.CreateRound1();
        var pc1 = pc.CreateRound1();
        pc.ReceiveRound1(phone1);
        phone.ReceiveRound1(pc1);
        var phone2 = phone.CreateRound2();
        var pc2 = pc.CreateRound2();
        pc.ReceiveRound2(phone2);
        phone.ReceiveRound2(pc2);
        return (phone, pc);
    }

    [Fact]
    public void Matching_pins_confirm_both_ways()
    {
        var (phone, pc) = Run("123456", "123456");

        Assert.True(pc.VerifyConfirm(phone.CreateConfirm(ClientNonce, ServerNonce, Fingerprint), ClientNonce, ServerNonce, Fingerprint));
        Assert.True(phone.VerifyConfirm(pc.CreateConfirm(ClientNonce, ServerNonce, Fingerprint), ClientNonce, ServerNonce, Fingerprint));
    }

    [Fact]
    public void Different_pins_do_not_confirm()
    {
        var (phone, pc) = Run("123456", "123457");

        Assert.False(pc.VerifyConfirm(phone.CreateConfirm(ClientNonce, ServerNonce, Fingerprint), ClientNonce, ServerNonce, Fingerprint));
    }

    [Fact]
    public void A_relay_with_its_own_certificate_is_detected()
    {
        var (phone, pc) = Run("123456", "123456");
        var relayFingerprint = RandomNumberGenerator.GetBytes(32);

        var fromPhone = phone.CreateConfirm(ClientNonce, ServerNonce, relayFingerprint);

        Assert.False(pc.VerifyConfirm(fromPhone, ClientNonce, ServerNonce, Fingerprint));
    }

    [Fact]
    public void A_tampered_message_is_rejected()
    {
        var phone = new JPakeExchange(isPhone: true, "phone-1", "server-1", "123456");
        var pc = new JPakeExchange(isPhone: false, "phone-1", "server-1", "123456");
        pc.CreateRound1();
        var message = phone.CreateRound1();
        message.ProofX1.R = message.ProofX2.R;

        Assert.Throws<CryptographicException>(() => pc.ReceiveRound1(message));
    }
}

public class PairingCoordinatorTests
{
    private readonly ManualTime _time = new();

    [Fact]
    public void Pairing_is_closed_until_opened_and_expires_after_120_seconds()
    {
        var pairing = new PairingCoordinator(_time);
        Assert.Null(pairing.Current);

        var offer = pairing.Open();
        Assert.Matches("^[0-9]{6}$", offer.Pin);
        Assert.Equal(16, offer.QrSecret.Length);

        _time.Advance(TimeSpan.FromSeconds(119));
        Assert.Same(offer, pairing.Current);
        _time.Advance(TimeSpan.FromSeconds(1));
        Assert.Null(pairing.Current);
        Assert.False(pairing.TryComplete(offer));
    }

    [Fact]
    public void An_offer_works_once()
    {
        var pairing = new PairingCoordinator(_time);
        var offer = pairing.Open();

        Assert.True(pairing.TryComplete(offer));
        Assert.False(pairing.TryComplete(offer));
        Assert.Null(pairing.Current);
    }

    [Fact]
    public void Only_three_pin_attempts_are_allowed()
    {
        var pairing = new PairingCoordinator(_time);
        var offer = pairing.Open();

        Assert.True(pairing.TryReservePinAttempt(offer));
        Assert.True(pairing.TryReservePinAttempt(offer));
        Assert.True(pairing.TryReservePinAttempt(offer));
        Assert.False(pairing.TryReservePinAttempt(offer));
        Assert.Equal(0, pairing.PinAttemptsLeft);
    }

    [Fact]
    public void Reopening_invalidates_the_earlier_offer()
    {
        var pairing = new PairingCoordinator(_time);
        var first = pairing.Open();
        pairing.Open();

        Assert.False(pairing.TryReservePinAttempt(first));
        Assert.False(pairing.TryComplete(first));
    }
}

public class FailureLimiterTests
{
    [Fact]
    public void Blocks_after_the_limit_and_recovers_after_the_window()
    {
        var time = new ManualTime();
        var limiter = new FailureLimiter(maxFailures: 2, TimeSpan.FromMinutes(1), time);

        limiter.RecordFailure("a");
        Assert.False(limiter.IsBlocked("a"));
        limiter.RecordFailure("a");
        Assert.True(limiter.IsBlocked("a"));
        Assert.False(limiter.IsBlocked("b"));

        time.Advance(TimeSpan.FromSeconds(61));
        Assert.False(limiter.IsBlocked("a"));
    }
}
