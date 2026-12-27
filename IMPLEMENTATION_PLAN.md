# AeroLink — Implementation Plan & Real-Device Test Checklist

## Stage 1 — Research & Feasibility (Completed)
- [x] Clone and inspect all 5 upstream repositories (`qualcomm-airdrop`, `mosey-bada`, `AirDrop-for-Everything`, `opendrop`, `owl`).
- [x] Verify licenses, root requirements, hardware requirements, and Apple-device test evidence.
- [x] Document honest unrooted OriginOS 6 / SM8750 AWDL blockers.
- [x] Author `PROJECT_RESEARCH.md`, `AWDL_DIAGNOSTICS.md`, `ARCHITECTURE.md`, and `IMPLEMENTATION_PLAN.md`.

## Stage 2 — Modular Android Project & Build System
- [x] Configure Gradle 8.8 + AGP 8.5.2 + Kotlin 2.0.21 + Jetpack Compose (no Play Services, no paid SDKs).
- [x] Create all 9 modules: `:awdl-backend`, `:airdrop-protocol`, `:file-manager`, `:transport-engine`, `:discovery-engine`, `:diagnostics`, `:receiver-service`, `:app-ui`, `:app`.
- [x] Configure `arm64-v8a` ABI targeting (plus standard debug APK packaging).
- [x] Implement AMOLED pitch-black UI with Main Receiver screen, Settings, Consent modal, and 7-stage Diagnostics screen.
- [x] Implement `ForegroundService`, permissions (`BLUETOOTH_ADVERTISE`, `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, Wi-Fi/multicast state), and MediaStore `Downloads/AeroLink` storage.

## Stage 3 — AirDrop Protocol Integration
- [x] Pure-Kotlin Apple binary plist (`bplist00`) encoder & decoder.
- [x] Pure-Kotlin DVZip (64 KiB framed zlib/stored + gzip fallback) encoder & decoder.
- [x] Pure-Kotlin POSIX `newc` / `newc-crc` / `odc` CPIO reader & writer with strict sanitization and AppleDouble skip.
- [x] Pure-Kotlin ECDSA P-256 self-signed X.509v3 certificate generator & TLS 1.2/1.3 `SSLServerSocket`.
- [x] HTTP/1.1 parser & response writer supporting `Expect: 100-continue`, `Content-Length`, and chunked transfer encoding.
- [x] AirDrop endpoints: `POST /Discover`, `POST /Ask` (consent callback, fresh TLS handling), `POST /Upload` (spooled DVZip/CPIO extraction into `Downloads/AeroLink`).
- [x] Unit tests covering codecs, malformed input rejection, path-traversal protection, and full TLS loopback `/Discover` → `/Ask` → `/Upload` transfer (single + multiple files + decline).

## Stage 4 — AWDL & BLE Discovery Integration
- [x] Implement real `BleContinuityAdvertiser` broadcasting Apple `0x004C` type `0x05` (`V1` legacy default, selectable `V2` and `OS 26` arm shapes).
- [x] Implement `AwdlProbe` performing read-only checks for SoC, kernel, `qca_cld3*` module hints, `awdl*`/`mosey*`/`wonder*` interfaces, Wi-Fi Aware feature, and `com.google.android.mosey` package presence.
- [x] Implement `SystemAwdlInterfaceBackend` that binds cleanly to any genuine OS-provided `awdl0` / `mosey0` / `wonder0` link-local IPv6 interface (`fe80::...%iface`), rejecting loopback/STA/P2P masquerading.
- [x] Implement `AirDropMdnsResponder` (RFC 6762 IPv6 `_airdrop._tcp.local.` PTR/SRV/TXT/AAAA) strictly scoped to the verified AWDL interface.
- [x] Document `ExternalBackendContract` for future privileged `owly` / daemon integration without polluting stock app permissions.
- [x] Ensure UI reports **exact blocker reason** on unrooted stock OriginOS 6 without faking discovery or silently switching to LAN.

## Stage 5 — Real-Device Testing Checklist (iQOO Neo 11 + iPhone XS)

Execute these tests physically on the **iQOO Neo 11 (V2520A, OriginOS 6, unrooted)** paired with **iPhone XS** (record exact iOS version). Do **NOT** mark AirDrop interoperability as verified until Test #7–#9 succeed over real AWDL!

| # | Test Case | Pass Criteria | Expected Result on Stock Unrooted Neo 11 |
|---|---|---|---|
| 0 | **Read-Only ADB Recon** | Record output of commands in `AWDL_DIAGNOSTICS.md` (`ro.soc.model`, `uname -a`, `ip -br link`, `dumpsys wifi`, `pm list packages`). | Confirms exact Wi-Fi chip/driver (`peach_v2`/WCN7851?) & Android 16 build. |
| 1 | **Receiver Service Startup** | Launch AeroLink, grant Bluetooth + Notification permissions, tap Start Receiving. Persistent foreground notification appears; state transitions `Offline → Initialising → Discoverable` or `Error` if AWDL blocked. | **Ready to test** (service & UI work unrooted). |
| 2 | **BLE Continuity Wake Advertisement** | Using a BLE scanner on iPhone XS or another phone (e.g., nRF Connect), verify manufacturer data `0x004C` payload starts with `05 12 ...` while receiver is active and stops on Stop Receiving. | **Ready to test** (public `BluetoothLeAdvertiser` API). |
| 3 | **AWDL Availability Check** | Open Diagnostics screen. Verify stages 1–2 show real device info, stage 3–4 accurately report whether `awdl0`/`mosey0`/`wonder0` exists. | **Expected BLOCKED** unless OriginOS 6 exposes an AWDL interface. |
| 4 | **iPhone AirDrop Visibility** | On iPhone XS (AirDrop = *Everyone for 10 Minutes* or share sheet open), open **Share → AirDrop** near the Neo 11. Does AeroLink appear? | **Expected FAIL** on unrooted stock OS without `awdl0`. |
| 5 | **Connection Negotiation** | Once an AWDL backend is present: verify `POST /Discover` and `POST /Ask` succeed over IPv6 link-local `awdl0:8771` TLS. | Blocked until Test #3 passes. (Protocol stack verified via Diagnostics loopback self-test.) |
| 6 | **Incoming Transfer Consent** | Verify heads-up notification and in-app modal display sender name, model, file list, sizes, and Accept/Decline. Verify Decline sends HTTP `403` and writes 0 bytes. | Verified via loopback unit test; live test blocked until Test #3 passes. |
| 7 | **Small File Transfer** | Send a small PNG/TXT (< 1 MB) from iPhone XS. Confirm SHA-256 match in `Downloads/AeroLink`. | Blocked until Test #3 passes. |
| 8 | **Large File Transfer** | Send a 50–200 MB video from iPhone XS. Confirm streaming progress, memory stability, and SHA-256 match. | Blocked until Test #3 passes. |
| 9 | **Multiple Files** | Send 5+ mixed photos/documents in one AirDrop batch. Confirm all arrive without collisions or AppleDouble `._*` junk files. | Blocked until Test #3 passes. |
| 10 | **Transfer Interruption & Recovery** | Cancel mid-transfer on sender or receiver, or walk out of range. Confirm partial temp file is cleaned up, UI resets cleanly, and next transfer succeeds. | Blocked until Test #3 passes. |

## Build & Verification Milestones
- [x] `gradle :airdrop-protocol:test :awdl-backend:testDebugUnitTest :discovery-engine:testDebugUnitTest` passes (10/10 passed, 0 failures).
- [x] `gradle :app:assembleDebug` succeeds and produces `AeroLink-debug.apk`.
- [x] Verify APK exists, inspect contents/manifest/ABIs/permissions, `apksigner` v2 signature verified, and record SHA-256 (`8543fe7dd48c8f85c60cd34052f881ef74bea784b32889d4bf0352b6e4fe7b1b`).
- [ ] Run Stage 5 physical device tests on iQOO Neo 11 + iPhone XS (not possible in build VM with no attached devices).
