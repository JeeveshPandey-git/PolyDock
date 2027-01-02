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
- TXT records: `id` (random server UUID), `pv` (protocol version), `ver` (versionName),
  `udp` (the UDP port in use). A phone that finds no `udp` record uses 47811.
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

### 3.1 QR text

```
polydock://pair?v=<protocolVersion>&id=<serverId>&h=<ip>,<ip>&p=<tcp port>&fp=<fingerprint>&s=<secret>
```

`fp` and `s` are base64url without padding. `h` lists the PC's IPv4 addresses and may be
empty; the phone then finds the PC by `id` through discovery.

### 3.2 Messages

```
phone -> Hello { role = PAIRING, device_id, device_name, client_nonce, protocol_version,
                 version_name, codename }
PC    -> pairing.challenge { server_nonce }
QR:   phone -> qr_proof { mac }
PIN:  phone -> jpake_round1,  PC -> jpake_round1
      phone -> jpake_round2,  PC -> jpake_round2
      phone -> jpake_confirm, PC -> jpake_confirm
PC    -> pairing.complete { pairing_key, server_id }
```

`device_id` is 1 to 64 characters of `A-Z a-z 0-9 - _`. `device_name` is only shown in the
PC's device list. The phone confirms first, so a wrong guess learns nothing about the PIN.

The PC refuses with `Error` and closes: `PAIRING_CLOSED` (screen not open, or the code
expired or was used) or `PAIRING_FAILED` (wrong code, or no PIN attempts left). A PIN
attempt is counted when the exchange starts, so abandoned exchanges count too.

### 3.3 Encodings

`LP(a, b, ...)` is each field as a `u32` length followed by its bytes. Strings are UTF-8 and
a number inside `LP` is a `u32`.

- J-PAKE participant IDs: `polydock-phone:<device_id>` and `polydock-pc:<server_id>`.
- The J-PAKE password is the six ASCII digits of the PIN. Big integers travel unsigned
  big-endian. Round payloads and proofs are those of BouncyCastle's `JPakeParticipant`, so
  use that library on both sides.
- `qr_proof = HMAC-SHA256(secret, LP("polydock pair qr", device_id, client_nonce,
  server_nonce, fingerprint))`
- `confirmation_key = SHA-256(LP("polydock pair jpake key", K))`, where `K` is the J-PAKE
  keying material, unsigned big-endian.
- `jpake_confirm.mac_tag = HMAC-SHA256(confirmation_key, LP(sender, phone participant ID,
  PC participant ID, client_nonce, server_nonce, fingerprint))`, where `sender` is `"phone"`
  or `"pc"`.

Golden values: `protocol/testvectors/auth-v1.properties`.

## 4. Session authentication (every connection)

```
phone -> Hello      { role, device_id, client_nonce[32], protocol_version,
                      version_name, codename }
PC    -> Challenge  { server_nonce[32], protocol_version, version_name, codename }
phone -> Auth       { mac = HMAC-SHA256(pairing_key, "client" || transcript) }
PC    -> AuthOk     { mac = HMAC-SHA256(pairing_key, "server" || transcript),
                      session_id, udp_secret[32] }
```

`transcript = SHA-256(LP(role, device_id, client_nonce, server_nonce,
phone protocol_version, PC protocol_version, fingerprint))`, where `role` is the
`ConnectionRole` number and `LP` is defined in section 3.3. A wrong `Auth`, including one
from an unknown device, gets no reply; the connection just closes. A new `CONTROL`
connection from a device replaces its old session.

A `PAIRING` connection sends `Hello`, passes the version check and then follows §3
instead of `Challenge` and `Auth`.

`BULK` and tunnel connections also send the `session_id` of the live `CONTROL`
connection and receive no new secret. When `CONTROL` closes, the whole session ends.

**Version mismatch.** If the protocol versions differ, the PC sends `VersionMismatch`
with both sides' version names and closes. Each app shows which side to update. This
happens before authentication, so it works during pairing too. No mixed-version
operation is attempted.

Unauthenticated connections are closed after 5 seconds (`PAIRING`: when the code expires).
Failed attempts, including version mismatches, are limited to 8 a minute per address.
Before authentication a control message is at most 16 KiB. The PC only accepts loopback,
private, link-local, unique-local and 100.64.0.0/10 addresses. Unauthenticated datagrams
are dropped silently.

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
    // Feature messages are added from field 100 in the phase that implements them.
    DiagnosticEcho diagnostic = 100;  // internal echo: { bool reply, bytes data }
    InputMessage input = 101;         // section 9
    SyncMessage sync = 102;           // section 10
    GamepadMessage gamepad = 103;     // section 11
  }
}
```

Input that must not be lost (key down/up, mouse buttons, gestures, typed text) goes
over `CONTROL`. The PC releases everything held if the session drops or no `Ping`
arrives for 6 seconds.

Files are described on `CONTROL` and their bytes travel on `BULK` (section 10).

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
| 0x05 | CONTROLLER_STATE | up | §6.1 (stream id 0) |
| 0x06 | POINTER_MOTION | up | §6.2 |
| 0x07 | STYLUS | up | §6.3 |
| 0x08 | TOUCH | up | §6.4 |
| 0x09 | LASER_POINTER | up | §6.5 |
| 0x7E | DIAGNOSTIC | both | internal echo: first byte 0 request, 1 reply, then data |
| 0x7F | KEEPALIVE | both | empty; every 1 s |

The PC learns the phone's UDP address from the first datagram that authenticates.

### 6.1 CONTROLLER_STATE (16 bytes)

A full Xbox 360 style snapshot, sent on change and at least 60 times a second while the
virtual controller is attached. The PC neutralises the controller after 200 ms of silence.

| Offset | Type | Field |
|---|---|---|
| 0 | u32 | sequence: rises by one per packet, never restarts within a session |
| 4 | u16 | buttons |
| 6 | u8 x 2 | left trigger, right trigger (0 to 255) |
| 8 | i16 x 4 | left X, left Y, right X, right Y; right and up are positive |

Button bits, from 0: A, B, X, Y, LB, RB, Back, Start, Guide, LS, RS, D-pad Up, Down, Left,
Right. Bit 15 is reserved: sent as zero, ignored on receipt.

The PC drops a packet whose sequence is not newer than the last one seen in the session
(serial number arithmetic, so a wrap is handled), including packets seen while detached.

### 6.2 POINTER_MOTION (8 bytes)

`i16 dx, i16 dy` in 1/16 pixel; `i16 scroll_x, i16 scroll_y` in wheel units (120 per
notch). Right and down are positive for `dx` and `dy`; right and up (away from the user)
are positive for scrolling. Lost packets are not resent. The PC keeps the part of a pixel
left over for the next packet.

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

## 9. Input suite (module `input`)

Pointer motion and scrolling use `POINTER_MOTION` datagrams (section 6.2). Everything else
is an `InputMessage` on `CONTROL`, so a button or key release cannot be lost.

| `InputMessage.event` | Direction | Content |
|---|---|---|
| `pointer_button` | phone to PC | `LEFT`, `RIGHT` or `MIDDLE`, with an action |
| `key` | phone to PC | a `KeyCode`, or an ASCII letter or digit for shortcuts; an action; modifier bits |
| `text` | phone to PC | up to 1024 UTF-16 units, typed as Unicode; newline is Enter, tab is Tab, other control characters are dropped |
| `presentation` | phone to PC | next, previous, start, end, black screen, white screen |
| `release_all` | phone to PC | release everything this phone holds |
| `state` | PC to phone | `enabled` (the safety switch) and capability bits |

- Actions: `TAP`, `DOWN`, `UP`. Modifier bits apply to `TAP`: Control 1, Alt 2, Shift 4,
  Windows 8.
- Capability bits: pointer 1, scroll 2, keyboard 4, text 8, presentation 16.
- The PC sends `state` when a session starts and whenever the switch changes. While it is
  off, everything except `release_all` is ignored.
- The PC tracks what each session holds and releases it when the session ends, on
  `release_all`, when the switch is turned off and at exit. A button or key held by two
  phones stays down until both release it.
- Presentation commands press Page Down, Page Up, F5, Esc, B and W in the focused window.

Golden values: `protocol/testvectors/input-v1.properties`.

## 10. Clipboard and file transfer (module `sync`)

Messages are `SyncMessage` on `CONTROL` (`Envelope` field 102); file bytes go over `BULK`.
Both are TLS. The change is additive, so `protocolVersion` stays 1.

| `SyncMessage.event` | Direction | Content |
|---|---|---|
| `state` | PC to phone | `clipboard_enabled`, `files_enabled`, capability flags: clipboard 1, files 2 |
| `clipboard` | both | `text`, `sequence`, `sha256` of the exact UTF-8 bytes |
| `offer` | sender | `transfer_id`, `name`, `size`, `mime_type`, `sha256` |
| `answer` | receiver | `transfer_id`, `accept`, `reason` |
| `progress` | receiver | `transfer_id`, `bytes_received` |
| `complete` | receiver | `transfer_id`, `ok`, `reason` |
| `cancel` | either | `transfer_id`, `reason` |

The PC sends `state` when a session starts and when a switch changes.

### 10.1 Clipboard

- Text only, at most 262,144 bytes of UTF-8. Larger or empty text, or a wrong hash, is ignored.
- `sequence` increases with each item a sender sends. A receiver ignores a value that is
  not greater than the last one it saw in the session.
- Echo guard: each side remembers the hash of the last item synced in either direction,
  with CRLF treated as LF, and does not send that item again by itself. A button press
  sends it regardless.
- The PC does not send content that Windows apps mark
  `ExcludeClipboardContentFromMonitorProcessing`. Android does not automatically send
  clips marked sensitive.

### 10.2 File transfer

- Phone transfer IDs are odd, PC transfer IDs are even.
- The phone opens the `BULK` connection in both directions, after an accepting `answer`.
  If a download connection reaches the PC before the `answer`, opening it accepts.
- At most 4 GiB a file and 16 active transfers a session.
- The PC accepts phone files by itself while file transfer is on. The phone asks its user.
- The receiver writes to a temporary file, checks the size and SHA-256, and only then
  publishes the file. Any failure, cancel or disconnect deletes the temporary file.
- An unanswered PC offer expires after 2 minutes. An accepted transfer whose `BULK`
  connection does not arrive, or that moves nothing for 30 seconds, is stopped.
- No resume. Resume belongs to the file shelf work.

### 10.3 BULK framing

After authentication the phone sends a 16-byte header:

| Offset | Type | Field |
|---|---|---|
| 0 | u32 | magic `0x50444246` ("PDBF") |
| 4 | u8 | direction: 1 upload (phone to PC), 2 download |
| 5 | u8 x 3 | zero |
| 8 | u64 | transfer ID |

The file's sender then writes chunks, each a `u32` length (1 to 65,536) followed by that
many bytes, and ends with a zero length. The receiver closes first; the sender waits for
that, so the tail is not cut off.

### 10.4 File names

Both sides clean a received name in the same way:

1. Keep what follows the last `/` or `\`.
2. Drop control and format characters; replace `< > : " | ? *` with `_`.
3. Trim leading spaces and trailing dots and spaces. An empty result becomes `file`.
4. Prefix `_` to a Windows reserved device name, with or without an extension.
5. Cut to 150 UTF-16 units, keeping an extension of up to 20.

An existing file is never overwritten.

Golden values: `protocol/testvectors/sync-v1.properties`.

## 11. Virtual gamepad (module `gamepad`)

State travels in `CONTROLLER_STATE` datagrams (section 6.1). Everything else is a
`GamepadMessage` on `CONTROL` (`Envelope` field 103). The change is additive and the
section 6.1 layout had never been implemented, so `protocolVersion` stays 1.

| `GamepadMessage.event` | Direction | Content |
|---|---|---|
| `attach` | phone to PC | plug in this session's virtual Xbox 360 controller; repeating it is harmless |
| `detach` | phone to PC | neutralise and unplug it |
| `status` | PC to phone | `state`, `enabled` (the safety switch), capability flags, `reason` |
| `rumble` | PC to phone | `large_motor`, `small_motor`, 0 to 255; both zero means stop |

- Module ID: `gamepad`. Capability flags: Xbox 360 pad 1, rumble 2.
- States: `READY` (driver present, nothing attached), `ATTACHED`, `DRIVER_MISSING`,
  `DISABLED`, `ERROR`.
- The PC sends `status` when a session starts, after `attach` and `detach`, when the switch
  changes and when a missing driver appears.
- The phone sends `attach` when its gamepad screen opens, and again on any `READY` while
  the screen is open. On leaving it sends one neutral state packet, then `detach`.
- The PC neutralises and unplugs the controller on `detach`, session end, the switch being
  turned off and exit.
- Rumble is forwarded at most about once every 30 ms. The latest value is always sent, so
  a stop is never lost. The phone stops vibrating whenever the state is not `ATTACHED`.

Golden values: `protocol/testvectors/gamepad-v1.properties`.
