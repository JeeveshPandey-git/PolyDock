# PolyDock architecture

Status: Phase 0 blueprint, updated for Phase 2 checkpoint 2C. Versions checked on 2026-12-26.

Roadmap (2027-01-01): second monitor, notification mirroring & quick reply, and the
drag-and-drop file shelf are cut. Planned hardware-peripheral modules: gamepad (2C), PC
audio / microphone and webcam, plus any small zero-driver utilities.

## 1. Overview

```mermaid
flowchart LR
  subgraph Phone["Android app (com.polydock.app)"]
    UI[Compose UI] --> HostA[Module host<br/>Foreground Service]
    HostA --> ModA[Feature modules]
    ModA --> TA[Transport]
  end
  subgraph PC["Windows app (PolyDock.Server)"]
    TB[Transport] --> HostB[Module host]
    HostB --> ModB[Feature modules]
    WPF[WPF tray UI] --> HostB
  end
  TA -- "TLS/TCP: control, bulk" --> TB
  TA <-- "Wi-Fi: AEAD over UDP<br/>USB: AEAD datagrams over TLS/TCP" --> TB
```

The phone always connects to the PC. This works the same over Wi-Fi and `adb reverse`.

## 2. Repository tree

Module projects are created in the phase that implements them, not as empty stubs.

```
PolyDock/
├─ version.json
├─ CLAUDE.md
├─ CHANGELOG.md
├─ .gitignore, .gitattributes, .editorconfig          (Phase 1)
├─ docs/
│  ├─ ARCHITECTURE.md
│  └─ PROTOCOL.md
├─ scripts/
│  ├─ bump-version.ps1
│  └─ usb-reverse.ps1                                 (Phase 1)
├─ protocol/
│  ├─ proto/polydock/v1/        control.proto, features/*.proto
│  └─ testvectors/              golden bytes checked by both platforms
├─ windows-server/
│  ├─ PolyDock.slnx
│  ├─ global.json, Directory.Build.props, Directory.Packages.props
│  ├─ src/
│  │  ├─ PolyDock.Server/                 WPF app, tray, pairing, settings, About
│  │  ├─ PolyDock.Server.Core/            IFeatureModule, module host, sessions
│  │  ├─ PolyDock.Server.Protocol/        generated messages, packet codec
│  │  ├─ PolyDock.Server.Transport/       TLS, UDP, tunnel, discovery, USB helper
│  │  └─ Modules/PolyDock.Server.Modules.<Name>/
│  ├─ native/PolyDock.VirtualCamera/      C++ media source (Phase 6)
│  └─ tests/
└─ android-client/
   ├─ settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml
   ├─ app/                        activity, UI, service, NSD discovery, Keystore, About
   ├─ core/module/                IFeatureModule, module host
   ├─ core/protocol/              generated messages, packet codec
   ├─ core/transport/             TLS, UDP, tunnel, pairing, session (plain JVM, no Android APIs)
   └─ feature/<name>/
```

Module names (`<name>`): `input`, `macropad`, `presenter`, `media`, `clipboard`,
`tablet`, `microphone`, `speaker`, `gamepad`, `webcam`. As built, `input` also holds the 2A
presentation commands and `sync` holds the clipboard and file transfer of checkpoint 2B.

## 3. Module contract

The same shape on both platforms: `PolyDock.Server.Core/Modules` in C# and
`android-client/core/module` in Kotlin.

| Member | Purpose |
|---|---|
| `Id` | Stable name, identical on both platforms |
| `ControlMessages`, `Streams` | What the host routes to the module; no two modules may claim the same |
| `Init` | Check drivers or permissions once; report `FeatureAvailability` |
| `Start`, `Stop` | Around each session; `Stop` releases all held input |
| `OnControl`, `OnDatagram` | Incoming traffic; the datagram path must not allocate |
| `OnPeerStatus` | What the other side reports for this feature |
| `Dispose` | End of the process |

Modules get a session object that sends control messages and datagrams; they never see
sockets. C# lifecycle calls are asynchronous. Kotlin calls are blocking and arrive on
network threads. The host catches module exceptions, marks that module unavailable and
keeps running. Each side sends `FeatureStatus` for every module at session start, so the
phone can grey out a feature the PC cannot provide and show why.

To add a feature: add its messages to the protocol, implement the module on both sides
and register it in `AppHost` (C#) and `PolyDockApplication` (Kotlin). The transport does
not change.

Bulk transfer (checkpoint 2B): the phone opens a connection with
`ModuleSession.openBulk()`, and on the PC `ModuleHost` hands it to the one registered
`IBulkModule`. Feature code still never creates sockets. A failed transfer does not
disable the module. Settings are not part of the contract: each app stores them and
passes them to the module.

`diagnostic` is an internal echo module that exercises both routes.

**Input (checkpoint 2A).** One `input` module serves the touchpad, the keyboard and the
presentation commands. On Windows it injects through `IInputInjector` (`SendInput`), so
tests never move the real cursor. On Android the logic is the plain JVM project
`feature/input`, and its Compose screens are in `app/.../ui/input`.

**Clipboard and files (checkpoint 2B).** One `sync` module (PROTOCOL.md §10). Windows
reaches the clipboard through `IClipboard` (`WpfClipboard`,
`AddClipboardFormatListener`), so tests never touch the real one, and saves to
`%USERPROFILE%\Downloads\PolyDock` unless changed. On Android the logic is the plain JVM
project `feature/sync`; MediaStore and the clipboard are in `app/.../data/SyncPlatform.kt`
and the screen in `app/.../ui/sync`. Android reads the clipboard only while the app has
focus; it can write the PC's text while the connection service runs. Images, URLs as a
separate type, the share sheet, the Quick Settings tile, the drop zone and resume are
still to do (Phase 3).

**Virtual gamepad (checkpoint 2C).** One `gamepad` module (PROTOCOL.md §11). Windows reaches
the driver through `IGamepadBackend` (`ViGEmBackend`, Nefarius.ViGEm.Client), so tests need
no driver. A missing ViGEmBus makes the module Degraded, not Unavailable, so it still runs,
tells the phone why and notices a later installation. On Android the logic is the plain JVM
project `feature/gamepad`; the screen and haptics are in `app/.../ui/gamepad`.

**Reconnect (Android).** A live session that drops is retried with waits of 1, 2, 4, 8,
16 and then 30 seconds, at most 8 times. A session that lasted 10 seconds resets the
count. Refusals (authentication, certificate, version, protocol) are not retried. A manual
disconnect cancels, and switching Wi-Fi/USB retries at once.

## 4. Feature map

| # | Module | Channel | Windows | Android | Phase |
|---|---|---|---|---|---|
| 1 | microphone | datagram up | Concentus decode, WASAPI render to virtual cable | `AudioRecord`, `MediaCodec` Opus | 4 |
| 2 | speaker | datagram down | WASAPI loopback, Concentus encode | `MediaCodec` Opus, `AudioTrack` | 4 |
| 3 | gamepad | control + datagram up | ViGEmBus Xbox 360 pad (done); other backends (not built) | Compose pad, haptics (done); editor, sensors (not built) | 2C, 5 |
| 4 | macropad | control | `SendInput`, process launch, Core Audio, PowerShell | Compose grid | 2 |
| 5 | input | control + datagram up | `SendInput` | multi-touch, IME | 2 |
| 6 | presenter | control + datagram up | slide keys in `input` (done); laser overlay (not built) | buttons, timer (done); gyroscope (not built) | 2 |
| 7 | tablet | datagram up | `InjectSyntheticPointerInput` (`PT_PEN`) | `MotionEvent` stylus axes | 3 |
| 8 | webcam | datagram up | MF H.264 decode, `MFCreateVirtualCamera` | CameraX, `MediaCodec` | 6 |
| 9 | clipboard (in `sync`) | control | text (done); images (not built) | buttons, foreground sync (done); share action, QS tile (not built) | 2B, 3 |
| - | file transfer (in `sync`) | control + bulk | picker, verified writes (done) | picker, MediaStore (done) | 2B |
| 10 | media | control + bulk | SMTC session manager, `IAudioSessionManager2` | Compose sliders | 2 |

## 5. Platform constraints that shape the design

| Constraint | Effect on PolyDock |
|---|---|
| `adb reverse` forwards stream sockets, not UDP | USB mode tunnels datagrams over dedicated TCP connections (PROTOCOL.md §7). Latency can spike under load because TCP retransmits and queues. |
| USB mode needs USB debugging on, `adb.exe` on the PC, and sometimes a vendor USB driver | "Zero-driver" is not guaranteed for every phone. The setup guide must say so. |
| ViGEmBus is retired (no further updates) | 2C uses an already-installed ViGEmBus behind `IGamepadBackend`, so VIIPER can be added later. VIIPER needs the `usbip-win2` driver. |
| VIIPER server is GPL-3.0, its client library MIT | Run the server as a separate process. Do not link `libVIIPER`. Review the licence before bundling it in an installer. |
| `MFCreateVirtualCamera` needs Windows 11 (build 22000) | On Windows 10 the webcam module offers only the OBS Virtual Camera fallback. |
| The virtual camera is a COM DLL registered in HKLM and loaded by Frame Server as Local Service | Native C++ DLL, admin rights at install, cross-account shared memory for frames. |
| Android 17 blocks LAN access for apps targeting SDK 37 without `ACCESS_LOCAL_NETWORK` | Request it at first Wi-Fi setup. If denied, offer USB mode or the system service picker. |
| Android 10+ blocks background clipboard reads | Phone-to-PC sync needs a foreground action: share, button, or a tile that opens a transparent activity. |
| Microphone and camera foreground services must start while the app is visible | The user starts these features from the app; they cannot be started remotely by the PC. |
| Windows blocks input injection into elevated windows from a normal process | Show a hint when an elevated window has focus. Do not run the server elevated by default. |
| Windows 10 has no supported TLS 1.3 in SChannel | Require TLS 1.2 or later, with 1.3 used on Windows 11. |

The LAN permission, ViGEmBus, VIIPER and virtual camera rows were checked on the web.
The others come from platform knowledge; confirm each in the phase that depends on it.

Minimum targets: Android 10 (`minSdk 29`, which has a platform Opus encoder) and
Windows 10 1809 (build 17763, for synthetic pointer injection).

## 6. Optional drivers

| Driver | Used by | If missing |
|---|---|---|
| ViGEmBus (VIIPER later) | gamepad | Gamepad reports "driver not detected"; other modules unaffected |
| VB-Cable or Virtual Audio Driver | microphone | Module disabled with setup guide |
| OBS Virtual Camera | webcam on Windows 10 | Module disabled with setup guide |

## 7. Security

- Pairing and session authentication: PROTOCOL.md §3 and §4.
- Secrets at rest: DPAPI (Windows), Android Keystore-wrapped storage (Android).
- The PC listens on private networks only; the installer adds matching firewall rules.
- Macros live on the PC. Approval is bound to a SHA-256 of the script, including the
  contents of any referenced script file, and is checked again before each run.
- Received file names are sanitised and confined to the receive folder.
- Logs never contain keystrokes, clipboard contents or keys.
- A paired device can type on the PC, so the tray UI lists devices and can revoke them.

## 8. Performance rules

- One receive loop per socket; buffers come from a pool and are returned after use.
- Real-time queues are short and drop the oldest item instead of growing.
- UI threads never touch sockets or codecs.
- Platform crypto APIs may still allocate small objects per packet on Android (GCM
  parameter specs). Measure in Phase 4 before optimising.

## 9. Versioning integration (implemented in Phase 1)

- **Android:** `app/build.gradle.kts` reads `../version.json` through the configuration
  cache friendly `providers.fileContents`, then sets `versionName`, `versionCode`,
  `BuildConfig.CODENAME` and `BuildConfig.PROTOCOL_VERSION`.
- **Windows:** `Directory.Build.props` reads `../version.json` and sets `Version`,
  `InformationalVersion`, `FileVersion` (`X.Y.Z.versionCode`) and assembly metadata.
  `IncludeSourceRevisionInInformationalVersion` is `false`. A build target writes
  `AppVersion.g.cs`.
- A missing or malformed field fails the build.

## 10. Dependency versions

Checkpoints 1A and 1B were built and tested by the owner. The Android dependencies added
in 1C (activity, lifecycle, CameraX, coroutines, BouncyCastle, ZXing) **have not been
restored or built yet**. `androidx.core`, `navigation3`, `datastore` and
`kotlinx.serialization` are planned and not used yet.

Evidence: **O** official or registry page, **T** Git release tag (the published package
is assumed to match), **S** third-party report, **U** not checked.

### Android

| Component | Version | Evidence |
|---|---|---|
| Kotlin + Compose compiler plugin | 2.5.0 | O |
| Android Gradle Plugin | 9.5.3 | S (9.5 requirements: O) |
| Gradle wrapper | 9.8.1 | O |
| JDK | 17 | O |
| compileSdk / targetSdk / minSdk | 37.1 / 37 / 29 | S / choice / choice |
| Compose BOM (Compose 1.13.1, Material 3 1.5.0) | 2026.12.00 | O |
| androidx.core | 1.20.0 | O |
| androidx.activity (compose) | 1.13.1 | O |
| androidx.lifecycle | 2.11.1 | O |
| androidx.navigation3 | 1.2.2 | O |
| androidx.datastore | 1.3.0 | O |
| androidx.camera | 1.7.0 | O |
| kotlinx.coroutines | 1.11.0 | T |
| kotlinx.serialization (controller profiles) | 1.13.0 | T |
| protobuf-javalite and protoc | 4.37.1 | T |
| protobuf-gradle-plugin | 0.10.1 | T |
| bcprov-jdk18on (J-PAKE) | 1.87 | T |
| com.google.zxing:core | 3.6.0 | T |
| junit | 4.13.2 | T |

Notes:
- AGP 9 has built-in Kotlin, so do not apply `org.jetbrains.kotlin.android`. Put
  `kotlin-gradle-plugin:2.5.0` on the root buildscript classpath to select Kotlin 2.5.0.
- Gradle is pinned to 9.8.1 (owner decision, 2026-12-26). It is inside Kotlin 2.5.0's
  fully tested range and above the 9.6.0 minimum of AGP 9.5.
- Accepted risk: 9.8.1 lacks security fixes released in 9.9.x, listed at
  https://blog.gradle.org/thirteen-gradle-vulnerabilities. Do not run Gradle in an
  untrusted copy of this repository, and revisit the pin when Kotlin supports a
  fixed Gradle.

### Windows

| Component | Version | Evidence |
|---|---|---|
| .NET SDK / runtime | 10.0.405 / 10.0.16 | O |
| Target framework | `net10.0-windows10.0.22621.0` | choice |
| Google.Protobuf | 3.37.1 | O |
| Grpc.Tools (protoc for C#) | 2.86.0 | S |
| BouncyCastle.Cryptography (J-PAKE) | 2.7.0 | O |
| QRCoder | 1.10.0 | T |
| NAudio | 3.4.0 | T |
| Concentus | 2.2.2 | O |
| Vortice.Direct3D11 / DXGI / MediaFoundation | 3.8.3 | O (MediaFoundation only) |
| Viiper.Client | 0.10.1 | O |
| Nefarius.ViGEm.Client | 1.21.256 | O |
| xunit.v3 | 4.0.4 | O |

xunit.v3 4.x runs on Microsoft Testing Platform, so `global.json` must select that
test runner. NAudio 3 renames the WASAPI classes, so NAudio 2 samples will not apply.

The tray icon uses WinForms `NotifyIcon`, the view models use a small base class and the
app wires its services by hand, so none of these needs a package.

## 11. Testing

- Unit tests on both platforms for packet codec, replay window, nonce construction,
  framing, version parsing and pairing.
- Cross-platform golden vectors, plus a C#/Java J-PAKE interoperability test in Phase 1.
- Each phase ends with a manual Wi-Fi and USB checklist on real hardware.
