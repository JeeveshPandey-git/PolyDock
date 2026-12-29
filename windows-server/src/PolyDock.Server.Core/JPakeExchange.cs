using System.Security.Cryptography;
using Google.Protobuf;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using Org.BouncyCastle.Crypto.Digests;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;
using PolyDock.Server.Protocol;
using PolyDock.Server.Protocol.V1;

namespace PolyDock.Server;

/// <summary>
/// One side of a PIN pairing: J-PAKE (RFC 8236, NIST 3072-bit group, SHA-256) plus key
/// confirmation bound to the TLS certificate. The PC uses the server side; the client
/// side exists so tests can act as a phone. Call the methods in order, once each.
/// </summary>
public sealed class JPakeExchange
{
    private readonly JPakeParticipant _participant;
    private readonly bool _isPhone;
    private readonly string _phoneId;
    private readonly string _pcId;
    private byte[]? _confirmationKey;

    /// <param name="isPhone">Which side this instance plays.</param>
    public JPakeExchange(bool isPhone, string deviceId, string serverId, string pin)
    {
        _isPhone = isPhone;
        _phoneId = PairingCrypto.PhoneParticipantId(deviceId);
        _pcId = PairingCrypto.PcParticipantId(serverId);
        _participant = new JPakeParticipant(
            isPhone ? _phoneId : _pcId,
            pin.ToCharArray(),
            JPakePrimeOrderGroups.NIST_3072,
            new Sha256Digest(),
            new SecureRandom());
    }

    public JPakeRound1 CreateRound1()
    {
        var payload = _participant.CreateRound1PayloadToSend();
        return new JPakeRound1
        {
            ParticipantId = payload.ParticipantId,
            Gx1 = Encode(payload.Gx1),
            Gx2 = Encode(payload.Gx2),
            ProofX1 = EncodeProof(payload.KnowledgeProofForX1),
            ProofX2 = EncodeProof(payload.KnowledgeProofForX2),
        };
    }

    /// <exception cref="CryptographicException">The peer's message is invalid.</exception>
    public void ReceiveRound1(JPakeRound1 message) => Guard(() =>
    {
        RequirePeer(message.ParticipantId);
        _participant.ValidateRound1PayloadReceived(new JPakeRound1Payload(
            message.ParticipantId,
            Decode(message.Gx1),
            Decode(message.Gx2),
            DecodeProof(message.ProofX1),
            DecodeProof(message.ProofX2)));
    });

    public JPakeRound2 CreateRound2()
    {
        var payload = _participant.CreateRound2PayloadToSend();
        return new JPakeRound2
        {
            ParticipantId = payload.ParticipantId,
            A = Encode(payload.A),
            Proof = EncodeProof(payload.KnowledgeProofForX2s),
        };
    }

    /// <exception cref="CryptographicException">The peer's message is invalid.</exception>
    public void ReceiveRound2(JPakeRound2 message) => Guard(() =>
    {
        RequirePeer(message.ParticipantId);
        _participant.ValidateRound2PayloadReceived(new JPakeRound2Payload(
            message.ParticipantId, Decode(message.A), DecodeProof(message.Proof)));
        var keyingMaterial = _participant.CalculateKeyingMaterial();
        _confirmationKey = PairingCrypto.ConfirmationKey(keyingMaterial.ToByteArrayUnsigned());
    });

    public JPakeConfirm CreateConfirm(
        ReadOnlySpan<byte> clientNonce, ReadOnlySpan<byte> serverNonce, ReadOnlySpan<byte> certificateFingerprint) => new()
    {
        ParticipantId = _isPhone ? _phoneId : _pcId,
        MacTag = ByteString.CopyFrom(Mac(_isPhone, clientNonce, serverNonce, certificateFingerprint)),
    };

    /// <summary>False means a wrong PIN, or someone between the two sides.</summary>
    public bool VerifyConfirm(
        JPakeConfirm message,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> serverNonce,
        ReadOnlySpan<byte> certificateFingerprint) =>
        message.ParticipantId == (_isPhone ? _pcId : _phoneId)
        && CryptographicOperations.FixedTimeEquals(
            message.MacTag.Span, Mac(!_isPhone, clientNonce, serverNonce, certificateFingerprint));

    private byte[] Mac(
        bool fromPhone, ReadOnlySpan<byte> clientNonce, ReadOnlySpan<byte> serverNonce, ReadOnlySpan<byte> fingerprint) =>
        PairingCrypto.ConfirmationMac(
            _confirmationKey ?? throw new InvalidOperationException("Round 2 is not complete."),
            fromPhone ? PairingCrypto.PhoneRole : PairingCrypto.PcRole,
            _phoneId,
            _pcId,
            clientNonce,
            serverNonce,
            fingerprint);

    private void RequirePeer(string participantId)
    {
        if (participantId != (_isPhone ? _pcId : _phoneId))
        {
            throw new CryptographicException("Unexpected J-PAKE participant.");
        }
    }

    private static void Guard(Action action)
    {
        try
        {
            action();
        }
        catch (Exception exception) when (exception is not (CryptographicException or OutOfMemoryException))
        {
            // BouncyCastle reports bad input with several unrelated exception types.
            throw new CryptographicException("Invalid J-PAKE message.", exception);
        }
    }

    // Integers travel unsigned big-endian.
    private static ByteString Encode(BigInteger value) => ByteString.CopyFrom(value.ToByteArrayUnsigned());

    private static BigInteger Decode(ByteString bytes) =>
        bytes.Length is > 0 and <= 384
            ? new BigInteger(1, bytes.ToByteArray())
            : throw new CryptographicException("Impossible integer length.");

    private static SchnorrProof EncodeProof(BigInteger[] proof) => new() { V = Encode(proof[0]), R = Encode(proof[1]) };

    private static BigInteger[] DecodeProof(SchnorrProof? proof) =>
        proof is null ? throw new CryptographicException("Missing proof.") : [Decode(proof.V), Decode(proof.R)];
}
