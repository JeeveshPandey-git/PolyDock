# Security review, Phase 1 (checkpoint 1D)

Done on 2026-12-31 by reading the C# and Kotlin code. It was not a penetration test, and
no tool or fuzzer was run.

## Reviewed and found sound

- **J-PAKE PIN pairing:** key confirmation covers the certificate fingerprint; PIN
  attempts are reserved before the exchange (3); the window lasts 120 s and is single use.
- **TLS pinning:** fresh context per connection, digest comparison of the certificate.
- **Key storage:** DPAPI (current user) on Windows; Keystore AES-256-GCM on Android, in
  `noBackupFilesDir`, with backup disabled.
- **Session authentication:** the HMAC transcript covers role, device ID, both nonces,
  both protocol versions and the fingerprint; comparisons are constant time.
- **Datagrams:** separate keys per direction, nonces unique per stream and sequence, the
  replay window moves only after the tag verifies.
- **`protocolVersion`:** enforced by the PC before pairing and authentication, and by the
  phone on the challenge, on `VersionMismatch` and on QR codes.

## Fixed

| Finding | Fix |
|---|---|
| Unauthenticated connection slots were shared, so one LAN host could block pairing | At most 4 pending connections per address |
| Control writes on the PC would have interleaved once modules send | `Session.SendAsync` serialises them |
| A UDP datagram could move a session to a non-local source address | Refused, as TCP already does |
| The PC could answer an `Error` with an `Error` | It no longer does |
| Bidirectional and other format characters stayed in discovered PC names and versions | Removed on Android |

## Accepted, low

- An on-path attacker who captures a datagram before the PC sees it can redirect the UDP
  route. This denies service only; the data stays encrypted.
- The mDNS `udp` value is unauthenticated. A spoofed value denies real-time streams only;
  datagrams still go to the authenticated address.
- `FailureLimiter` clears every entry when it holds more than 1024 addresses.
- Derived datagram keys and the unprotected certificate bytes are not wiped from memory.
- An unreadable Android pairing file loads as empty, so the next save overwrites it.
