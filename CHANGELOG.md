# Changelog

All notable changes to PolyDock are recorded here. Add notes under **Unreleased**;
`scripts/bump-version.ps1` moves them into a dated release section.

## [Unreleased]

### Added
- Windows server backbone (checkpoint 1B): TLS listener and encrypted UDP socket, QR and
  PIN (J-PAKE) pairing, session authentication, protocol version refusal, DNS-SD
  advertising, `adb reverse` USB mode, and a dark WPF window with a tray icon.
- Pairing and authentication golden vectors in `protocol/testvectors/auth-v1.properties`.
- Android client backbone (checkpoint 1C): dark Compose UI, mDNS discovery and USB mode,
  QR and PIN pairing, certificate-pinned TLS and encrypted UDP, USB datagram tunnel,
  Keystore-protected paired PC storage, protocol version update prompt, foreground
  service and About screen.

## [0.1.0-alpha] - 2026-12-26 - "Anchor"

Version code 1, protocol version 1.

### Added
- Phase 0 blueprint: `version.json`, `scripts/bump-version.ps1`, `CLAUDE.md`,
  `docs/ARCHITECTURE.md` and `docs/PROTOCOL.md`.
