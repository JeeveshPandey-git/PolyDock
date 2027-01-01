# PolyDock: working rules for AI and human contributors

PolyDock is an Android-to-Windows companion suite with 13 features.
Display string: `PolyDock v<versionName> ("<codename>")`, read from `/version.json`.

- Android package: `com.polydock.app`
- Windows root namespace: `PolyDock.Server`
- Design: `docs/ARCHITECTURE.md`. Wire format: `docs/PROTOCOL.md`.

## Phase status

| Phase | Scope | Status |
|---|---|---|
| 0 | Blueprint and versioning | Approved |
| 1 | Backbone: scaffolding, protocol + tests, discovery, pairing, USB, service, tray, About | Complete: verified on Windows and Android by the owner, tagged `v0.1.0-alpha`. Phone mDNS and camera QR still need a device |
| 2 | Touchpad & keyboard, macro pad, presentation remote, media & volume mixer | 2A (touchpad, keyboard, presentation commands; `PROTOCOL.md` section 9) built, unit tested, live tested on the emulator and committed. 2B (clipboard and file sync; section 10), moved forward from Phase 3 by the owner, reported working by the owner on 2027-01-01; file transfer over USB not yet tested. Laser pointer, macro pad and media not started |
| 3 | Clipboard, file shelf, notifications, drawing tablet | Text clipboard and basic file transfer are in 2B. The rest not started |
| 4 | PC microphone, PC speaker | Not started |
| 5 | Multi-mode controller and layout editor | Not started |
| 6 | Webcam, second monitor, release packaging | Not started |

**Work one phase at a time. Never start the next phase without the owner's approval.**

## Working mode

- With repository write access: edit files directly and list every file changed.
- Without it: provide complete drop-in files with exact relative paths. Never use
  placeholders such as `// ... existing code` unless a small patch was requested.
- Never claim a command, build or test ran unless it did.

## Layout

```
version.json  scripts/  protocol/  windows-server/  android-client/  docs/
```

## Toolchain

- Gradle is pinned to `9.8.1` in `android-client/gradle/wrapper/gradle-wrapper.properties`.
  Do not upgrade it without the owner's approval (see `docs/ARCHITECTURE.md` section 10).

## Versioning

- `/version.json` is the only place release metadata is edited.
- Release: `.\scripts\bump-version.ps1 -Version "0.2.0-beta" -Codename "Harbor"`
- Raise `protocolVersion` (`-ProtocolVersion N`) for any incompatible wire change.
- Never hardcode a version, codename or protocol number in source.

## Engineering rules

1. Every feature behaves the same over Wi-Fi and USB (`adb reverse`). Feature code
   talks to the transport abstraction and never opens sockets itself.
2. Phone initiates every connection. `adb reverse` carries TCP only, so USB mode
   tunnels datagrams over TCP.
3. Authenticate every session. All TCP is TLS; all datagrams are AES-256-GCM.
   Drop anything unauthenticated without replying.
4. Never reset a datagram sequence number inside a session (GCM nonce reuse).
5. Creating, importing or editing a script macro needs approval on the PC. The
   phone triggers macros by ID and can never send script text or a command line.
6. One isolated `IFeatureModule` per feature per platform. Modules do not reference
   each other. A module failure or missing driver disables that module only.
7. No per-packet heap allocations in audio, video or input loops: use `ArrayPool<byte>`
   on Windows and preallocated buffer pools on Android.
8. Release all held keys, mouse buttons, pen, touch and controller state when a
   session drops.
9. Add golden test vectors in `protocol/testvectors` for every binary layout.

## Known issues

- 2A: with the 3 second delay, "Send text" into Notepad repeats the last letter of the
  second word. Minor; leave it until the owner asks.

## Out of scope

No power or privacy controls (lock, sleep, shutdown, Wake-on-LAN, ring phone) and no
live PC hardware monitor. Only the 13 specified features.

## Commands (valid from Phase 1)

```powershell
# Run each line from the repository root.
cd windows-server; dotnet test --solution PolyDock.slnx
cd android-client; .\gradlew.bat test assembleDebug
```
