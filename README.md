# AeroLink — Native AirDrop Receiver for Android

AeroLink is a clean-room, modular Android AirDrop receiver project targeting the **iQOO Neo 11 (China `V2520A`, Snapdragon 8 Elite / SM8750, OriginOS 6, unrooted, ARM64)** with **iPhone XS** as the primary test sender.

## Download APK

- **Direct download:** [`AeroLink.apk` (`2.1 MB`, ARM64, `v0.1.0-alpha`)](https://github.com/Pennywise-007/AeroLink/raw/main/releases/AeroLink.apk)
- **SHA-256:** `fb05e7bf97619055dec1f4ba7a550a9da8246d811ded3dd55ed6dbd08f36bcea` (see [`releases/SHA256SUMS.txt`](releases/SHA256SUMS.txt))
- **Install:** Download on your phone and open it (allow **Install unknown apps** if prompted), or run `adb install AeroLink.apk`.

## Current Reality (Honest Status)

- **Implemented & buildable today:**
  - Full modular Kotlin architecture (9 Gradle modules, zero Google Play Services, zero NDK requirement).
  - Pure-Kotlin AirDrop protocol engine (`bplist00`, DVZip 64 KiB framed zlib/stored + gzip fallback, streaming POSIX `newc`/`odc` CPIO, pure-Kotlin EC P-256 self-signed X.509v3 TLS, HTTP/1.1 `/Discover`, `/Ask`, `/Upload`).
  - Real Apple Continuity BLE wake advertiser (`0x004C`, type `0x05`, `Legacy v1` / `V2` / `OS 26` arms) via Android `BluetoothLeAdvertiser`.
  - RFC 6762 IPv6 mDNS `_airdrop._tcp.local.` responder strictly bound to a verified AWDL interface.
  - Scoped MediaStore `Downloads/AeroLink` persistence with atomic `IS_PENDING` publishing, filename sanitization, AppleDouble `._*` skipping, collision avoidance, and size/free-space budgets.
  - Foreground receiver service + explicit Accept/Decline consent modal & heads-up notification.
  - 7-stage evidence-backed Diagnostics screen + isolated `127.0.0.1` TLS loopback protocol self-test + exportable text report.
  - AMOLED pitch-black Jetpack Compose UI.
- **Blocked on stock unrooted OriginOS 6:**
  - **AWDL link layer (`awdl0`).** Stock unrooted Android blocks `CAP_NET_ADMIN`, `CAP_NET_RAW`, `AF_PACKET`, `nl80211`, kernel module loading, and Qualcomm `qcacld-3.0` raw `00:17:f2` Action / unassociated `0x0088` QoS Data TX. Without an OS-exposed `awdl0`/`mosey0`/`wonder0` interface, an iPhone XS will **not** list the unrooted phone under **Share → AirDrop**.
  - AeroLink **never** fakes `awdl0`, silently switches to LAN/Quick Share/LocalSend/QR codes, or asks you to root the phone.

See:
- [`PROJECT_RESEARCH.md`](PROJECT_RESEARCH.md) — Verified analysis of all 5 upstream repos & licenses.
- [`AWDL_DIAGNOSTICS.md`](AWDL_DIAGNOSTICS.md) — Hardware/firmware feasibility report & read-only ADB checks.
- [`ARCHITECTURE.md`](ARCHITECTURE.md) — Modular architecture, Mermaid diagrams, and security model.
- [`IMPLEMENTATION_PLAN.md`](IMPLEMENTATION_PLAN.md) — Staged plan & 10-step physical test checklist.
- [`NOTICE`](NOTICE) — Third-party notices and MIT attribution.

## Reproducible Build Instructions

Requirements: **JDK 17+**, **Android SDK (API 35)**, and **Gradle 8.8+** (`ANDROID_HOME` configured).

```bash
# Run all JVM & Android unit tests
gradle test

# Build installable ARM64 debug APK
gradle :app:assembleDebug
```

Output APK:
`app/build/outputs/apk/debug/app-debug.apk`
