using System.Security.Cryptography;

namespace PolyDock.Server.Tests;

public class DatagramCipherTests
{
    private static readonly Vectors V = Vectors.Datagram;
    private static readonly byte Version = (byte)V.Number("protocolVersion");
    private static readonly uint Session = (uint)V.Number("sessionId");

    private static DatagramSealer Sealer(string direction = "c2s") => new(V.Bytes($"key.{direction}"), Version, Session);

    private static DatagramOpener Opener(string direction = "c2s") => new(V.Bytes($"key.{direction}"), Version, Session);

    private static byte[] Buffer() => new byte[DatagramHeader.MaxDatagramSize];

    [Fact]
    public void Derive_matches_golden_keys()
    {
        var keys = DatagramKeys.Derive(V.Bytes("udpSecret"), Session);

        Assert.Equal(V.Bytes("key.c2s"), keys.ClientToServer);
        Assert.Equal(V.Bytes("key.s2c"), keys.ServerToClient);
    }

    [Theory]
    [InlineData("pointer")]
    [InlineData("video")]
    [InlineData("keepalive")]
    public void Encrypt_matches_golden_datagram(string name)
    {
        using var aes = new AesGcm(V.Bytes($"key.{V.Text($"{name}.direction")}"), DatagramHeader.TagSize);
        var destination = Buffer();

        var written = DatagramCrypto.Seal(aes, V.Header(name), V.Bytes($"{name}.payload"), destination);

        Assert.Equal(V.Bytes($"{name}.datagram"), destination[..written]);
    }

    [Theory]
    [InlineData("pointer")]
    [InlineData("video")]
    [InlineData("keepalive")]
    public void Open_recovers_golden_payload(string name)
    {
        using var opener = Opener(V.Text($"{name}.direction"));
        var plaintext = Buffer();

        var opened = opener.TryOpen(V.Bytes($"{name}.datagram"), plaintext, out var header);

        Assert.True(opened);
        Assert.Equal(V.Header(name), header);
        Assert.Equal(V.Bytes($"{name}.payload"), plaintext[..header.PayloadLength]);
    }

    [Fact]
    public void Sealer_starts_each_stream_at_sequence_zero_and_counts_up()
    {
        using var sealer = Sealer();
        var destination = Buffer();
        var payload = V.Bytes("pointer.payload");

        var written = sealer.Seal(StreamType.PointerMotion, 0, DatagramFlags.None, 1_000_000, payload, destination);
        Assert.Equal(V.Bytes("pointer.datagram"), destination[..written]);

        sealer.Seal(StreamType.PointerMotion, 0, DatagramFlags.None, 1_000_001, payload, destination);
        Assert.True(DatagramHeader.TryParse(destination.AsSpan(0, written), out var second));
        Assert.Equal(1u, second.Sequence);

        written = sealer.Seal(StreamType.Keepalive, 0, DatagramFlags.None, 2_000_000, default, destination);
        Assert.Equal(V.Bytes("keepalive.datagram"), destination[..written]);
    }

    [Fact]
    public void Sealer_refuses_to_reach_the_sequence_limit()
    {
        using var sealer = new DatagramSealer(V.Bytes("key.c2s"), Version, Session, firstSequence: 0xFFFEFFFF);
        var destination = Buffer();

        sealer.Seal(StreamType.Keepalive, 0, DatagramFlags.None, 0, default, destination);

        Assert.Throws<InvalidOperationException>(
            () => sealer.Seal(StreamType.Keepalive, 0, DatagramFlags.None, 0, default, destination));
    }

    [Fact]
    public void Sealer_accepts_the_largest_payload_and_rejects_one_byte_more()
    {
        using var sealer = Sealer();
        var destination = Buffer();

        var written = sealer.Seal(StreamType.WebcamVideo, 0, DatagramFlags.None, 0, new byte[1156], destination);
        Assert.Equal(1200, written);

        Assert.Throws<ArgumentException>(
            () => sealer.Seal(StreamType.WebcamVideo, 0, DatagramFlags.None, 0, new byte[1157], destination));
    }

    [Theory]
    [InlineData(10)]  // session id, authenticated as header
    [InlineData(20)]  // timestamp, authenticated as header
    [InlineData(28)]  // ciphertext
    [InlineData(51)]  // tag
    public void Opener_rejects_a_modified_datagram(int offset)
    {
        using var opener = Opener();
        var datagram = V.Bytes("pointer.datagram");
        datagram[offset] ^= 0x01;

        Assert.False(opener.TryOpen(datagram, Buffer(), out _));
    }

    [Fact]
    public void Opener_rejects_a_replay()
    {
        using var opener = Opener();
        var datagram = V.Bytes("pointer.datagram");
        var plaintext = Buffer();

        Assert.True(opener.TryOpen(datagram, plaintext, out _));
        Assert.False(opener.TryOpen(datagram, plaintext, out _));
        Assert.Equal(new byte[8], plaintext[..8]);
    }

    [Fact]
    public void A_forged_datagram_does_not_use_up_its_sequence_number()
    {
        using var opener = Opener();
        var forged = V.Bytes("pointer.datagram");
        forged[^1] ^= 0x01;

        Assert.False(opener.TryOpen(forged, Buffer(), out _));
        Assert.True(opener.TryOpen(V.Bytes("pointer.datagram"), Buffer(), out _));
    }

    [Fact]
    public void Opener_rejects_the_other_direction_key()
    {
        using var opener = Opener("s2c");

        Assert.False(opener.TryOpen(V.Bytes("pointer.datagram"), Buffer(), out _));
    }

    [Fact]
    public void Opener_rejects_another_protocol_version_or_session()
    {
        using var otherVersion = new DatagramOpener(V.Bytes("key.c2s"), (byte)(Version + 1), Session);
        using var otherSession = new DatagramOpener(V.Bytes("key.c2s"), Version, Session + 1);

        Assert.False(otherVersion.TryOpen(V.Bytes("pointer.datagram"), Buffer(), out _));
        Assert.False(otherSession.TryOpen(V.Bytes("pointer.datagram"), Buffer(), out _));
    }
}
