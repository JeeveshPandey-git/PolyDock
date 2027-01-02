# Changelog

All notable changes to PolyDock are recorded here. Add notes under **Unreleased**;
`scripts/bump-version.ps1` moves them into a dated release section.

## [Unreleased]

### Added
- Virtual gamepad (checkpoint 2C): a landscape Xbox-style controller on the phone that
  drives a virtual Xbox 360 controller on the PC through ViGEmBus, with rumble sent back
  as phone vibration. The PC has an on/off switch, works without the driver installed,
  and unplugs the controller on disconnect, toggle-off or stop.
- `CONTROLLER_STATE` datagrams and `GamepadMessage` control messages, with golden vectors
  in `protocol/testvectors/gamepad-v1.properties`.
- Clipboard and file sync (checkpoint 2B): two-way text clipboard with loop suppression,
  and two-way file transfer with SHA-256 verification, progress and cancel. The PC saves
  to `Downloads\PolyDock` (changeable) and the phone to `Download/PolyDock`.
- `SyncMessage` control messages and `BULK` file framing, with golden vectors in
  `protocol/testvectors/sync-v1.properties`.
- Input Suite (checkpoint 2A): touchpad with tap, two-finger scroll, three buttons and drag
  lock; keyboard with text, utility keys and sticky modifiers; presentation remote with a
  timer. The PC has a switch that turns phone input off, and releases anything held when a
  phone disconnects.
- `POINTER_MOTION` datagrams and `InputMessage` control messages, with golden vectors in
  `protocol/testvectors/input-v1.properties`.
- Windows server backbone (checkpoint 1B): TLS listener and encrypted UDP socket, QR and
  PIN (J-PAKE) pairing, session authentication, protocol version refusal, DNS-SD
  advertising, `adb reverse` USB mode, and a dark WPF window with a tray icon.
- Pairing and authentication golden vectors in `protocol/testvectors/auth-v1.properties`.
- Android client backbone (checkpoint 1C): dark Compose UI, mDNS discovery and USB mode,
  QR and PIN pairing, certificate-pinned TLS and encrypted UDP, USB datagram tunnel,
  Keystore-protected paired PC storage, protocol version update prompt, foreground
  service and About screen.
- Module contract and host on both platforms with an internal diagnostic echo module
  (checkpoint 1D).
- The PC advertises its UDP port in DNS-SD, and the phone uses it (47811 if absent).
- Android reconnects a dropped session with bounded exponential backoff.
- `docs/SECURITY_REVIEW.md`.

### Changed
- Roadmap: Second Monitor, Notification Mirroring & Quick Reply and the Drag-and-Drop
  File Shelf are cut.
- The Android activity handles rotation itself instead of being recreated.
- The Android paired PC file also stores the UDP port; older files still load.

### Known issues
- With the 3 second delay, "Send text" into Notepad typed the first word correctly, then
  repeated the last letter of the second word. Minor; cause not confirmed, not yet fixed.

### Security
- Received file names are cleaned against path traversal and reserved Windows names.
- Limited pending unauthenticated connections per address, serialised PC control writes,
  refused UDP route changes to non-local addresses and removed disguising characters
  from discovered PC names.

## [0.1.0-alpha] - 2026-12-26 - "Anchor"

Version code 1, protocol version 1.

### Added
- Phase 0 blueprint: `version.json`, `scripts/bump-version.ps1`, `CLAUDE.md`,
  `docs/ARCHITECTURE.md` and `docs/PROTOCOL.md`.
