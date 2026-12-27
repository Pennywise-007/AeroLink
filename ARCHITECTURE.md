# AeroLink — Modular Architecture

## Overview

AeroLink separates **protocol**, **discovery**, **wireless link backend**, **transport**, **storage**, **diagnostics**, **foreground service orchestration**, and **Jetpack Compose UI** into independent Gradle modules so the AWDL backend can be swapped without modifying application logic or UI.

## Gradle Module Graph

```mermaid
flowchart TD
    app[":app (APK assembly & Manifest)"]
    ui[":app-ui (Jetpack Compose AMOLED UI)"]
    svc[":receiver-service (Foreground Service & Orchestrator)"]
    disc[":discovery-engine (BLE Continuity 0x05 + mDNS _airdrop._tcp)"]
    proto[":airdrop-protocol (bplist00, DVZip, CPIO, TLS HTTPS /Discover /Ask /Upload)"]
    awdl[":awdl-backend (AwdlBackend SPI, Stock Probe, System awdl0 Binding)"]
    tx[":transport-engine (Loop-free IPv6/TLS listener & Transfer State Machine)"]
    fm[":file-manager (MediaStore Downloads/AeroLink, Validation & Budgets)"]
    diag[":diagnostics (7-Stage Evidence-Based Diagnostic Engine)"]

    app --> ui
    app --> svc
    ui --> svc
    ui --> diag
    ui --> fm
    svc --> disc
    svc --> proto
    svc --> awdl
    svc --> tx
    svc --> fm
    svc --> diag
    tx --> proto
    tx --> awdl
    tx --> fm
    disc --> awdl
    diag --> awdl
    diag --> disc
```

## Module Responsibilities

| Module | Type | Responsibility | Key Contracts |
|---|---|---|---|
| `:awdl-backend` | Android library | Abstracts AWDL hardware/interface availability. Never fakes interfaces. | `AwdlBackend`, `AwdlState`, `StockUnrootedProbeBackend`, `SystemAwdlInterfaceBackend`, `ExternalBackendContract` |
| `:airdrop-protocol` | Pure Kotlin/JVM | Pure AirDrop wire stack: Apple binary plist (`bplist00`) codec, DVZip 64 KiB framed codec (+ gzip fallback), POSIX `newc`/`odc` CPIO reader/writer, self-signed EC X.509v3 certificate generator, HTTP/1.1 parser & framing, `/Discover`, `/Ask`, `/Upload` handlers, filename sanitizer & AppleDouble filter. Zero Android dependencies — 100% JVM unit-testable. | `BinaryPlist`, `DvZip`, `CpioArchive`, `AirDropIdentity`, `AirDropHttpServer`, `AirDropConstants`, `SafeFileName` |
| `:file-manager` | Android library | Safe persistent storage in `Downloads/AeroLink` via MediaStore (`IS_PENDING` atomic commit on API 29+), duplicate name numbering (`photo (1).jpg`), free-space receive budget (30%, floor 1 GiB), max-size caps, no auto-execution, recent transfer history persistence. | `AeroLinkStorage`, `StoredFileResult`, `TransferRecord`, `TransferHistoryStore` |
| `:transport-engine` | Android library | Binds `AirDropHttpServer` strictly to a validated `awdl0` (or explicit diagnostic loopback) socket address, tracks active transfer progress/cancellation/multi-file status, bridges `/Ask` consent requests with a bounded 60s suspension timeout to the UI/notification layer. | `AirDropTransportEngine`, `IncomingConsentRequest`, `TransferProgressState` |
| `:discovery-engine` | Android library | 1. **BLE Continuity Advertiser:** Real `BluetoothLeAdvertiser` broadcasting Apple company ID `0x004C`, type `0x05`, length `0x12` (supports Legacy `V1`, `V2`, and `OS 26` arm shapes).<br>2. **mDNS `_airdrop._tcp.local.` Responder:** Minimal RFC 6762 IPv6 multicast DNS responder (PTR/SRV/TXT/AAAA) bound **only** to an active `awdl0` interface (`WifiManager.MulticastLock` managed cleanly). Never silently falls back to LAN pretending to be AirDrop. | `BleContinuityAdvertiser`, `BleAdvertPayload`, `AirDropMdnsResponder`, `DiscoveryState` |
| `:diagnostics` | Android library | Runs read-only, evidence-backed checks for the 7 required pipeline stages: (1) Hardware detected, (2) Driver detected, (3) AWDL backend available, (4) AWDL interface operational, (5) Apple discovery advertisement active, (6) AirDrop service reachable, (7) End-to-end transfer verified. Also generates an exportable diagnostic JSON/text report for real-device debugging. | `DiagnosticRunner`, `DiagnosticStage`, `DiagnosticReport`, `DiagnosticStatus` |
| `:receiver-service` | Android library | `ForegroundService` (`connectedDevice`) owning wake/multicast locks, runtime state machine (`Offline`, `Initialising`, `Discoverable`, `Receiving`, `Error`), BLE advert + AWDL backend + transport lifecycle, incoming transfer notifications with Accept/Decline actions, and user settings persistence (device name, visibility, BLE payload shape, size limit). | `AeroLinkService`, `AeroLinkController`, `ReceiverState`, `AeroLinkSettings` |
| `:app-ui` | Android library (Compose) | AMOLED pitch-black (`#000000`) Material 3 UI with white typography, subtle grey secondary surfaces, minimal green (`#30D158`) verified indicators, smooth status pulse animation. Screens: Main Receiver screen, Settings sheet/section, Incoming Transfer Consent modal, Diagnostics screen (7 distinct stages with evidence detail + copy report). Zero placeholder buttons. | `AeroLinkApp`, `MainScreen`, `DiagnosticsScreen`, `ConsentDialog`, `AeroLinkTheme` |
| `:app` | Android application | Application entry point, `MainActivity`, manifest permissions, launcher icons, signing/packaging config targeting `arm64-v8a` (plus debug universal/arm64 build). | `AeroLinkApplication`, `MainActivity` |

---

## Native AirDrop Receive Pipeline (Target Flow)

```mermaid
sequenceDiagram
    participant iPhone as iPhone XS (iOS)
    participant BLE as AeroLink BLE (0x004C / 0x05)
    participant AWDL as AwdlBackend (awdl0)
    participant mDNS as mDNS (_airdrop._tcp.local.)
    participant HTTPS as AirDropHttpServer (:8771 TLS)
    participant UI as AeroLinkService & Consent UI
    participant Store as MediaStore (Downloads/AeroLink)

    BLE-->>iPhone: Continuity Type 0x05 AirDrop wake adv
    Note over iPhone: Wakes AWDL radio
    iPhone->>AWDL: AWDL PSF/MIF sync + IPv6 link-local (fe80::)
    iPhone->>mDNS: PTR _airdrop._tcp.local. (ff02::fb:5353%awdl0)
    mDNS-->>iPhone: PTR + SRV(:8771) + TXT(flags=137) + AAAA
    iPhone->>HTTPS: POST /Discover (bplist00)
    HTTPS-->>iPhone: 200 OK (ReceiverComputerName, Model, MediaCapabilities)
    Note over iPhone: Shows AeroLink in Share -> AirDrop
    iPhone->>HTTPS: POST /Ask (fresh TLS conn, SenderComputerName, Files[])
    HTTPS->>UI: Request user consent (<= 60s timeout)
    UI-->>HTTPS: Accept / Decline
    HTTPS-->>iPhone: 200 OK (or 403 Declined)
    iPhone->>HTTPS: POST /Upload (application/x-dvzip or cpio/gzip)
    HTTPS->>Store: Stream -> validate -> atomic MediaStore write
    HTTPS-->>iPhone: 200 OK
```

> **Stock unrooted reality check:** Steps 1 (`BLE`) and 4–6 (`HTTPS`, `UI`, `Store`) are implemented and functional on stock OriginOS 6. Step 2 (`AWDL`) is honestly blocked on unrooted stock firmware because no `awdl0` interface exists; Step 3 (`mDNS`) only binds when a real `awdl0` interface is operational.

---

## Why Pure Kotlin Over Mandatory Rust JNI?

1. **Reproducible Gradle build with zero NDK/cargo-ndk requirement:** Builds deterministically with only JDK + Android SDK on any machine.
2. **Protocol logic cleanly decoupled:** `:airdrop-protocol` is a zero-Android-dependency pure JVM module with fast unit tests (round-trips for bplist00, DVZip, CPIO, TLS `/Discover`→`/Ask`→`/Upload` loopback).
3. **Zero native crash surface & smaller APK** for unrooted users.
4. **Future Rust / `owly` Integration Contract:** If a privileged AWDL backend (such as `owly` from `qualcomm-airdrop` running in a separate rooted environment) is introduced later, it attaches cleanly through `AwdlBackend` — either by exposing a real `awdl0` interface detected by `SystemAwdlInterfaceBackend` or via a local authenticated UNIX domain socket (`ExternalBackendContract`).

---

## Security Design

- **Explicit consent required** before accepting any incoming `/Upload` (both in-app dialog and heads-up notification action). No silent auto-accept by default.
- **No automatic execution** of received files; files are written as passive items in `Downloads/AeroLink`.
- **Path-traversal & archive-bomb protection:** Strict single-segment filename sanitization (rejects `/`, `\`, `..`, NUL, control chars, leading dots / AppleDouble `._*`), maximum archive members (512), metadata body cap (1 MiB), configurable transfer size limit (default 2 GiB), and free-space budget (30% of available storage, keeping at least 1 GiB free).
- **Duplicate filename protection:** Atomic MediaStore creation with `name (1).ext`, `name (2).ext` disambiguation.
- **Fresh TLS connection handling:** Mirrors Apple `sharingd` behavior where `/Ask` arrives on a new TLS connection after `/Discover`; `/Upload` requires a previously accepted `/Ask` on that same TLS session.
- **No unrestricted LAN file server:** The HTTPS server **never** binds `0.0.0.0` or `::` automatically during normal receiver operation. It binds exclusively to a verified `awdl0` link-local IPv6 address. A local loopback-only (`127.0.0.1`) self-test button exists solely on the Diagnostics screen to verify the protocol stack end-to-end without touching any network interface.
- **Honest status reporting:** The UI and Diagnostics never mark a stage green unless backed by live runtime evidence (never fakes AWDL availability or Apple discovery).
