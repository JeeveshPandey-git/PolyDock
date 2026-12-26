# PolyDock protocol, version 1

Status: Phase 0 design, for review. All multi-byte integers are **big-endian**.

## 1. Endpoints and channels

| Port | Use |
|---|---|
| TCP 47810 | TLS: control, bulk, and datagram tunnels (role chosen per connection) |
| UDP 47811 | Encrypted datagrams, Wi-Fi only |

USB mode needs one mapping: `adb reverse tcp:47810 tcp:47810`. Ports are configurable.

| Connection role | Carries |
|---|---|
| `PAIRING` | First-time pairing only (§3) |
| `CONTROL` | Session messages, keys and buttons, feature commands |
| `BULK` | Files, clipboard images, album art |
| `TUNNEL_REALTIME` | USB only: audio and input datagrams |
| `TUNNEL_VIDEO` | USB only: video datagrams |

## 2. Discovery

- DNS-SD service type `_polydock._tcp`, instance name = PC name.
- TXT records: `id` (random server UUID), `pv` (protocol version), `ver` (versionName).
- Windows uses the native DNS-SD API; Android uses `NsdManager`.
- Discovery is a hint only. Trust comes from the pinned certificate.
- Fallbacks: manual IP and QR code.

## 3. Pairing (first time)

The PC holds a self-signed ECDSA P-256 certificate. The phone pins the SHA-256 of
its DER encoding. TLS 1.2 is the minimum.

Pairing is possible only while the user has opened the pairing screen on the PC.
The code expires after 120 seconds and works once.

**QR path.** The QR holds: protocol version, server ID, addresses, port, certificate
fingerprint, and a random 128-bit one-time secret. The phone verifies the fingerprint
during TLS, then proves the secret with an HMAC over both sides' nonces.

**PIN path.** A 6-digit PIN is too weak to use as an HMAC key, because an attacker
could try all values offline. PolyDock runs **J-PAKE** (RFC 8236; NIST 3072-bit group,
SHA-256) over TLS. Both key-confirmation MACs also cover the certificate fingerprint
each side saw, so a machine in the middle fails. Three failures invalidate the PIN.

On success the PC generates a random 256-bit **pairing key**, sends it inside TLS, and
both sides store it with the peer's ID. Unpairing deletes it.

## 4. Session authentication (every connection)

```
phone -> Hello      { role, device_id, client_nonce[32], protocol_version,
                      version_name, codename }
PC    -> Challenge  { server_nonce[32], protocol_version, version_name, codename }
phone -> Auth       { mac = HMAC-SHA256(pairing_key, "client" || transcript) }
PC    -> AuthOk     { mac = HMAC-SHA256(pairing_key, "server" || transcript),
                      session_id, udp_secret[32] }
```

`transcript` = SHA-256 over the length-prefixed role, device ID, both nonces, both
protocol versions and the certificate fingerprint.

A `PAIRING` connection sends `Hello`, passes the version check and then follows §3
instead of `Challenge` and `Auth`.

`BULK` and tunnel connections also send the `session_id` of the live `CONTROL`
connection and receive no new secret. When `CONTROL` closes, the whole session ends.

**Version mismatch.** If the protocol versions differ, the PC sends `VersionMismatch`
with both sides' version names and closes. Each app shows which side to update. This
happens before authentication, so it works during pairing too. No mixed-version
operation is attempted.

Unauthenticated connections are closed after 5 seconds (`PAIRING`: when the code expires). Failed attempts are rate
limited. Unauthenticated datagrams are dropped silently.

## 5. Control messages

Framing: `u32 length` followed by a Protobuf `Envelope`. Maximum 1 MiB.

```proto
syntax = "proto3";
package polydock.v1;

message Envelope {
  uint32 request_id = 1;            // 0 = no reply expected
  oneof body {
    Hello hello = 10;
    Challenge challenge = 11;
    Auth auth = 12;
    AuthOk auth_ok = 13;
    VersionMismatch version_mismatch = 14;
    PairingMessage pairing = 15;
    Ping ping = 16;                 // every 2 s; also used to estimate clock offset
    Pong pong = 17;
    Error error = 18;
    FeatureStatus feature_status = 19;
    StreamControl stream = 20;      // start, stop, parameters, keyframe request
  }
  // Feature messages are added from field 100 in the phase that implements them.
}
```

Input that must not be lost (key down/up, mouse buttons, gestures, typed text) goes
over `CONTROL`. The PC releases everything held if the session drops or no `Ping`
arrives for 6 seconds.

Bulk transfers send a header (ID, name, size, SHA-256, resume offset) and then raw
chunks of up to 64 KiB.

## 6. Datagram format

Maximum datagram: **1200 bytes**. Header 28 bytes, tag 16 bytes, payload up to 1156.

```
 0               1               2               3
+---------------+---------------+---------------+---------------+
|          magic 0x5044         | protocol ver  |  stream type  |   0
+---------------+---------------+---------------+---------------+
|     flags     |   stream id   |        payload length         |   4
+---------------+---------------+---------------+---------------+
|                          session id                           |   8
+---------------------------------------------------------------+
|                           sequence                            |  12
+---------------------------------------------------------------+
|                                                               |  16
|                    timestamp, microseconds                    |
+-------------------------------+-------------------------------+
|        fragment index         |        fragment count         |  24
+-------------------------------+-------------------------------+
|              payload (ciphertext, payload length)             |  28
+---------------------------------------------------------------+
|                   AES-GCM tag (16 bytes)                      |
+---------------------------------------------------------------+
```

| Field | Rules |
|---|---|
| protocol ver | Must equal the session's protocol version |
| flags | `0x01` keyframe, `0x02` codec config, `0x04` discontinuity; other bits zero |
| stream id | Instance within a type, for example controller 0 to 3 |
| payload length | Plaintext bytes, excluding the tag |
| sequence | Per (type, stream id, direction); starts at 0 once per session |
| timestamp | Sender's monotonic clock; all fragments of a frame share it |
| fragment index / count | Unfragmented packets use 0 / 1 |

### Encryption

- AES-256-GCM. The 28-byte header is the additional authenticated data.
- One key per direction: `HKDF-SHA256(ikm = udp_secret, salt = session_id,
  info = "polydock udp c2s" | "polydock udp s2c")`.
- Nonce (12 bytes): `stream type (1) || stream id (1) || 0x00 x 6 || sequence (4)`.
- Sequence numbers **never restart within a session**, even if a stream is stopped and
  started again. Open a new session before any sequence reaches `0xFFFF0000`.
- Receivers keep a 1024-packet replay window per stream and update it only after the
  tag verifies.

### Stream types

| ID | Name | Direction | Payload |
|---|---|---|---|
| 0x01 | MIC_AUDIO | up | one Opus packet |
| 0x02 | SPEAKER_AUDIO | down | one Opus packet |
| 0x03 | WEBCAM_VIDEO | up | H.264 Annex B fragment |
| 0x04 | DISPLAY_VIDEO | down | H.264 or HEVC Annex B fragment |
| 0x05 | CONTROLLER_STATE | up | §6.1 |
| 0x06 | POINTER_MOTION | up | §6.2 |
| 0x07 | STYLUS | up | §6.3 |
| 0x08 | TOUCH | up | §6.4 |
| 0x09 | LASER_POINTER | up | §6.5 |
| 0x7F | KEEPALIVE | both | empty; every 1 s |

The PC learns the phone's UDP address from the first datagram that authenticates.

### 6.1 CONTROLLER_STATE (18 bytes + 2 per extra axis)

A full snapshot, sent on change and at least 60 times a second. The PC neutralises the
controller after 200 ms of silence.

| Offset | Type | Field |
|---|---|---|
| 0 | u32 | buttons |
| 4 | i16 × 4 | left X, left Y, right X, right Y |
| 12 | u16 × 2 | left trigger, right trigger |
| 16 | u8 | hat: 0 neutral, 1 up, then clockwise to 8 |
| 17 | u8 | extra axis count N |
| 18 | i16 × N | extra axes (steering, pedals, throttle, yaw), order set by the profile |

Button bits: 0 A/Cross, 1 B/Circle, 2 X/Square, 3 Y/Triangle, 4 LB/L1, 5 RB/R1,
6 Back/Share, 7 Start/Options, 8 L3, 9 R3, 10 Guide/PS, 11 touchpad click,
12–31 extra buttons. Axis signs: right and up are positive.

### 6.2 POINTER_MOTION (8 bytes)

`i16 dx, i16 dy` in 1/16 pixel; `i16 scroll_x, i16 scroll_y` in wheel units (120 per
notch). Lost packets are not resent.

### 6.3 STYLUS (2 bytes + 12 per sample)

`u8 sample_count, u8 reserved`, then per sample:

| Offset | Type | Field |
|---|---|---|
| 0 | u8 | flags: `0x01` in range, `0x02` contact, `0x04` barrel 1, `0x08` barrel 2, `0x10` eraser |
| 1 | u8 | reserved |
| 2 | u16 × 2 | x, y as 0–65535 across the mapped region |
| 6 | u16 | pressure 0–65535 |
| 8 | i8 × 2 | tilt X, tilt Y in degrees |
| 10 | u16 | microseconds after the header timestamp |

While the pen is in range the phone repeats the last state every 50 ms. Lift and
out-of-range states are sent three times. The PC lifts the pen after 200 ms of silence.

### 6.4 TOUCH (2 bytes + 8 per contact)

`u8 contact_count, u8 reserved`, then per contact: `u8 id, u8 flags (0x01 contact),
u16 x, u16 y, u16 pressure`. A full snapshot: a contact that disappears is lifted.
Repeat and timeout rules match STYLUS. A count of 0 is sent three times.

### 6.5 LASER_POINTER (6 bytes)

`u16 x, u16 y, u8 flags (0x01 visible), u8 reserved`. Absolute position, so loss is
harmless.

### Media rules

- Audio: 48 kHz Opus, 10 ms frames by default; mono microphone, stereo speaker.
  Jitter buffer adjustable from 20 to 200 ms.
- Video: codec config is resent before every keyframe. An incomplete frame is dropped
  and a keyframe requested through `StreamControl`. No forward error correction in v1.

## 7. USB datagram tunnel

`adb reverse` cannot carry UDP, so each datagram, unchanged and still encrypted, is
written to a tunnel connection as `u16 length` + datagram, after authentication.

- `TCP_NODELAY` is set.
- Audio and input use `TUNNEL_REALTIME`; video uses `TUNNEL_VIDEO`, so large frames
  cannot delay input.
- Senders drop stale queued datagrams instead of buffering. After dropping video they
  send or request a keyframe.

## 8. Changing the protocol

Raise `protocolVersion` in `/version.json` for any change an older peer would
misread. Adding optional Protobuf fields does not require it. Never reuse a field
number or stream type ID.
