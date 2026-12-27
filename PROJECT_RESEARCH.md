# AeroLink — Open-Source Project Research

*Last verified: 2026-12-27 against shallow clones of all five upstream repositories.*

## Executive Summary

None of the five inspected repositories enables **native Apple AirDrop over AWDL on a stock, unrooted Android phone** using only public Android APIs.

- **Only two projects** demonstrate real Qualcomm Android AWDL interoperability (`qualcomm-airdrop` and `mosey-bada`), and **both require root / privileged system modifications** (a patched `qcacld-3.0` kernel module loaded in RAM, or KernelSU + `wonder.ko` + extracted privileged `mosey_server` binaries).
- **One project** (`AirDrop-for-Everything`) offers a clean MIT-licensed protocol design and verified wire constants/quirks, **but explicitly has no AWDL driver on Android** (its Android shell is LAN-only).
- **Two projects** (`opendrop` and `owl`) are the foundational GPLv3 reference implementations for the AirDrop application protocol and AWDL link layer on Linux/macOS with active monitor-mode radios — useful for protocol cross-checking and academic reference, **not vendored** into AeroLink due to GPLv3 copyleft licensing.

---

## Repository-by-Repository Analysis

### 1. `Th0rgal/qualcomm-airdrop`
- **URL:** https://github.com/Th0rgal/qualcomm-airdrop
- **Verified Commit:** `main` (HEAD inspected 2026-12-27; docs dated Nov–Dec 2026)
- **License:** **MIT** for original scripts, Magisk module, and Android app (`Copyright (c) 2026 Thomas Marchand`). Kernel patches `patches/0001-*` and `patches/0002-*` modify Qualcomm `qcacld-3.0` / `qca-wifi-host-cmn` and are **GPL-2.0**.
- **Architecture:**
  - Android app (`android-app/`, Kotlin/Compose) with `AirDropBleWake.kt` (Apple Continuity `0x004C`, type `0x05` BLE wake advertisement), foreground service, Quick Settings tile, share target, and overlay UI.
  - Userspace daemon: patched static `aarch64-musl` build of `owly` (`t4t5/omdrop-owl` lineage) running standalone without D-Bus/`nl80211`, driving `awdlmon0` via `PF_PACKET` and exposing `awdl0` via `/dev/net/tun`, plus Android IPv6 RPDB policy routing (`table 250`).
  - Kernel layer: RAM-only `rmmod`/`insmod` of an ABI-matched patched `qca_cld3_peach_v2.ko` adding concurrent `awdlndi0` (`WMI_VDEV_TYPE_NDI=7`) + `awdlmon0` (`ARPHRD_IEEE80211_RADIOTAP`), raw `00:17:f2` Action + `0x0088` QoS Data TX bypass, and `WMI_VDEV_ADD_MAC_ADDR_TO_RX_FILTER_CMDID` hardware 802.11 ACK filter. Stock Wi-Fi firmware stays unmodified.
- **Android Compatibility:** Demonstrated on Android 15 (kernel `6.6.46`, Motorola Razr 60 Ultra `leap_geuw`, SM8750 / WCN7851 `peach_v2`, `qca_cld3_peach_v2.ko` `5.2.1.114E`). Community PRs report porting to Xiaomi 15 (SM8750 / WCN7851 `peach_v2` `5.2.1.119O`, HyperOS 3 / kernel `6.6.118`) and OnePlus 7 Pro.
- **Root Requirements:** **YES — strictly required** (Magisk or KernelSU). Must unload/reload `qca_cld3_*.ko`, open `PF_PACKET` / `/dev/net/tun`, configure `ip -6 rule`, and access sysfs tunables. Zero `/boot` or `/vendor` edits, SELinux Enforcing, reboot restores stock Wi-Fi.
- **Hardware Requirements:** Qualcomm `qcacld-3.0` chipsets (`peach_v2`/WCN7851, `WCN7850`, `WCN6855`) **with exact OEM kernel & WLAN source tree** matching the running firmware build ABI (`modversions` CRCs + struct layouts such as `struct cfg80211_ops` size). Rebuilding required after every OTA.
- **Missing Components for iQOO Neo 11:**
  - No vivo/iQOO Neo 11 (`V2520A`, OriginOS 6, Android 16) kernel module or ABI verification.
  - No unrooted execution path.
  - Fixed single-channel discovery (high latency vs native iOS dynamic channel sequence) and legacy-rate TX (`awdl_phy=0`, 6 Mbps) without firmware Block-Ack/A-MPDU.
  - SoftAP hotspot cannot run concurrently with the AWDL monitor vdev (WCN7851 policy manager limit).
- **Verified with Apple Devices?** **YES.** Documented real-device verification on Razr 60 Ultra against Apple-silicon MacBook Air (`m2air`, SHA-256 verified 65,602-byte transfer) plus README reports of iPhone Air / iPhone 13 mini bidirectional transfers.
- **Reusable in AeroLink (with MIT attribution):**
  - BLE Continuity `0x004C` type `0x05` advertisement format and Android `BluetoothLeAdvertiser` design (`AirDropBleWake.kt`).
  - Documented Android FUSE gotcha (`renameat2(RENAME_NOREPLACE)` returns `EINVAL` on `/sdcard`), dual-port `/Discover` (`8770`/`8771`) note, and Gate 0 read-only recon methodology (without root).
  - **NOT reusable here:** Kernel patches `0001`/`0002` (require root + unlocked bootloader + exact kernel sources, explicitly prohibited by AeroLink restrictions).

---

### 2. `FeelLiao/mosey-bada`
- **URL:** https://github.com/FeelLiao/mosey-bada
- **Verified Commit:** `718f321` (2026-06-14, `update readme`)
- **License:** **No LICENSE file present in repository.** Readme states *"For research and debugging purposes only. Not for commercial use."* (All rights reserved by default under copyright law — **DO NOT copy code from this repository.**) Included XML permission stub is AOSP Apache-2.0.
- **Architecture:**
  - KernelSU module (`module_mosey/`) magic-mounting overlays into `/odm/` and `/system_ext/`.
  - `mosey_server` (**external proprietary Rust binary**, not bundled — extracted from OnePlus GLO or Pixel vendor images) + `libmosey_daemon_ffi.so` registering Binder service `com.google.android.moseyservice.IMoseyService`.
  - `mosey_bridge` (C/NDK root daemon) exposing TCP `:19539` to translate commands into Binder transactions / `mosey-control.sh`.
  - `MoseyBridgeShim` privileged system app (`priv-app`) holding `BLUETOOTH_PRIVILEGED`, `LOCAL_MAC_ADDRESS`, `MANAGE_WIFI_INTERFACES`, `NETWORK_FACTORY`, `CREATE_APP_SPECIFIC_NETWORK`, `CONNECTIVITY_USE_RESTRICTED_NETWORKS`, `LOCATION_HARDWARE`, running `RawMdnsEngine` on `mosey0` and TLS listener on `:19541`.
- **Android Compatibility:** Targets Chinese ROMs that have `mosey_service` SELinux context mappings and a compatible Qualcomm `wonder.ko` kernel driver (with `wondertap` support).
- **Root Requirements:** **YES — strictly required** (KernelSU, magic mount to `/odm` and `/system_ext`, custom `sepolicy.rule` allowing `ksu` domain `packet_socket`, `netlink_generic_socket`, `netlink_route_socket`, `service_manager add`, and `priv-app` signature/system permissions).
- **Hardware Requirements:** Qualcomm Wi-Fi chipsets with `wonder.ko` supporting `wondertap`, **plus** proprietary Google/OEM `mosey_server` and `libmosey_daemon_ffi.so` binaries. Disconnects regular Wi-Fi (`wlan0`) during use due to Qualcomm concurrency limits in that path.
- **Missing Components for iQOO Neo 11:**
  - Proprietary `mosey_server` / `libmosey_daemon_ffi.so` binaries are external and not licensed for redistribution.
  - No evidence that stock unrooted OriginOS 6 on iQOO Neo 11 exposes `IMoseyService` or `wonder.ko` to third-party apps.
  - No explicit open-source license on project code.
- **Verified with Apple Devices?** README targets the external "Bada" / Mosey bridge ecosystem (Google's AirDrop-compatible service on OnePlus/Pixel). No independent verification log, packet capture, or SHA-256 transfer receipt is included in the repository itself.
- **Reusable in AeroLink:** **Knowledge only** — confirms the exact privileged Android permissions (`MANAGE_WIFI_INTERFACES`, `LOCAL_MAC_ADDRESS`, `NETWORK_FACTORY`, `CONNECTIVITY_USE_RESTRICTED_NETWORKS`) and SELinux capabilities (`packet_socket`, `netlink_generic_socket`) required for a system-level `mosey0`/`wonder.ko` AWDL bridge. AeroLink's diagnostics probe passively checks whether `com.google.android.mosey` / `mosey0` / `wonder0` exist on the host OS without modifying anything.

---

### 3. `BenItBuhner/AirDrop-for-Everything`
- **URL:** https://github.com/BenItBuhner/AirDrop-for-Everything
- **Verified Commit:** `34bdc8d` (2026-10-24, `security: Oct 2026 CVE sweep (#1)`)
- **License:** **MIT** (`Copyright (c) 2026 AirDrop-for-Everything contributors`). Contains `NOTICE` documenting clean-room reimplementation provenance (`t4t5/omdrop-owl`, `brentkearney/omdrop-awdl`, `brentkearney/omdrop-plugin` [MIT], `seemoo-lab/opendrop` [GPLv3, not vendored], `jedbillyb/owl` [GPLv3, not vendored]).
- **Architecture:**
  - Synchronous Rust protocol core (`crates/core/`, `airdrop-core`): mDNS (`_airdrop._tcp.local.`), TLS (`rustls` + `rcgen`), HTTP/1.1 (`/Discover`, `/Ask`, `/Upload`), binary plist (`plist` crate), DVZip (64 KiB big-endian framed zlib/stored blocks + gzip fallback), `newc`/`odc` CPIO, AWDL action-frame parser, and BLE Continuity advert payload builder (`arm` variants: `"A"` OS 26, `"V2"` Aug-2025, `"B"` 2019/2020).
  - C ABI (`crates/ffi/`) for platform shells.
  - Thin Android Kotlin/Compose skeleton (`shells/android/`) using `cargo-ndk` + JNI (`A4eCore.kt`), `WifiManager.MulticastLock`, and SAF file staging.
  - Desktop CLI (`a4e`), GUI (`a4e-gui`), and macOS SwiftUI shell (`shells/macos/`).
- **Android Compatibility:** Android shell compiles over JNI (`arm64-v8a`, `armeabi-v7a`, `x86_64`), **but README explicitly confirms:** *"No AWDL on Android. There is no AWDL driver, so this shell is LAN-only: it interoperates with other AirDrop-for-Everything instances and with Macs that browse all interfaces, but cannot be seen by stock Apple devices in their AirDrop picker."*
- **Root Requirements:** None (because it omits AWDL on Android).
- **Hardware Requirements:** Standard Wi-Fi/LAN for inter-instance testing; AWDL hardware (`awdl0` on macOS or Linux + `owl`/`brcmfmac-awdl`) for real stock Apple device discovery.
- **Missing Components:**
  - No AWDL driver/backend on Android.
  - Android shell lacks a Foreground Service, runtime `BLUETOOTH_ADVERTISE` handling, and real Apple `SenderRecordData` Contacts-Only verification.
  - Android shell saves into app-private `getExternalFilesDir(DIRECTORY_DOWNLOADS)/drops` rather than public MediaStore Downloads.
- **Verified with Apple Devices?** Protocol design is derived from `omdrop-awdl`/`omdrop-plugin` (which interoperate with macOS/iOS on `awdl0`). Repo's own automated tests run codecs + TLS loopback on `127.0.0.1` and Python LAN tests — not stock Android-to-iPhone over AWDL.
- **Reusable in AeroLink (reimplemented cleanly in Kotlin under MIT credit, zero GPL code):**
  - Exact wire constants (`AIRDROP_PORT = 8771`, `_airdrop._tcp.local.`, TXT `flags = 137`, `DeviceSupportFlags = 0x7ff`, `application/x-dvzip`, `0x004C` type `0x05`).
  - Protocol quirks: fresh TLS connection requirement for `/Ask`, `ReceiverMediaCapabilities: {"Version": 1}`, `FileBomPath`, `safe_name` sanitization, AppleDouble `._*` skipping, free-space byte budget, concurrent upload limiting, and `Expect: 100-continue`.
  - DVZip 64 KiB block framing (`0x80000000` stored bit) + POSIX `newc` CPIO layout.
  - BLE Continuity advert arm formats (`B` legacy 2019/2020, `V2`, and `A` OS 26).

---

### 4. `seemoo-lab/opendrop`
- **URL:** https://github.com/seemoo-lab/opendrop
- **Verified Commit:** `11fe7ba` (2026-08-17, `Update README.md`)
- **License:** **GPL-3.0** (`Copyright (C) 2018 Milan Stute, Alexander Heinrich`). **NOT copied or vendored into AeroLink.**
- **Architecture:** Python 3 CLI implementing AirDrop HTTP/TLS endpoints (`/Discover`, `/Ask`, `/Upload`), `zeroconf` IPv6 mDNS announcement, `libarchive` CPIO/gzip extraction, and Apple Root CA verification (`apple_root_ca.pem`).
- **Android Compatibility:** None directly (Python + `libarchive` + requires `awdl0` interface from macOS or Linux `owl`).
- **Root Requirements:** Indirectly requires root on Linux via `owl` (and requires root on Android for any raw Wi-Fi interface).
- **Hardware Requirements:** Active monitor-mode Wi-Fi radio via `owl` on Linux, or native macOS `awdl0`.
- **Missing Components:** No AWDL layer itself, no BLE Continuity wake advertiser, no Android app/service, outdated Python dependency stack (`libarchive` native library), GPL-3.0 license incompatibility for MIT/Apache-2.0 app bundling.
- **Verified with Apple Devices?** **YES** (historical academic reference by SEEMOO Lab, TU Darmstadt; tested against iOS and macOS over `awdl0`, though Apple has added BLE/protocol changes in newer iOS versions).
- **Reusable in AeroLink:** Publicly documented AirDrop protocol knowledge and cross-checking of endpoint behavior only (clean-room reimplementation; no GPLv3 code copied).

---

### 5. `seemoo-lab/owl`
- **URL:** https://github.com/seemoo-lab/owl
- **Verified Commit:** `0ee3263` (2026-10-12, `Update README.md`)
- **License:** **GPL-3.0** (`COPYING`). **NOT copied or vendored into AeroLink.**
- **Architecture:** C/CMake userspace daemon implementing AWDL (`src/`: `channel`, `election`, `frame`, `peers`, `rx`, `schedule`, `state`, `sync`, `tx`, `version`, `wire`) using `libpcap`, `libev`, and `libnl-3`/`libnl-genl-3`/`libnl-route-3` to create a virtual `awdl0` TUN/TAP interface with link-local IPv6 (`fe80::...`).
- **Android Compatibility:** None out of the box (targets Linux desktop + macOS; requires `libpcap`, `libev`, `libnl`, `/dev/net/tun`, and an **active monitor-mode** Wi-Fi card with frame injection and hardware ACK support).
- **Root Requirements:** **YES** — requires `CAP_NET_ADMIN` and `CAP_NET_RAW` (monitor mode, raw frame injection, TAP interface creation, IPv6 neighbor table updates).
- **Hardware Requirements:** Wi-Fi card supporting **active monitor mode with raw frame injection** (recommended: Atheros AR9280). Does not work concurrently with AP association on stock OWL, and explicitly does not support VMs/WSL or unprivileged Android apps.
- **Missing Components:** No Qualcomm `qcacld-3.0` backend, no AirDrop application protocol, no BLE wake, GPL-3.0 license, requires root.
- **Verified with Apple Devices?** **YES** (MobiCom '18 and USENIX Security '19 peer-reviewed research by Milan Stute et al., TU Darmstadt).
- **Reusable in AeroLink:** Academic AWDL framing/timing knowledge only. AeroLink documents `owly`/`owl` as a future external backend integration target via `AwdlBackend` if a privileged/system AWDL interface becomes available.

---

## Comparison Matrix

| Repository | License | Android Shell | AWDL Layer | Requires Root | Stock Unrooted Android Native AirDrop? | Real Apple Device Test Evidence |
|---|---|---|---|---|---|---|
| `Th0rgal/qualcomm-airdrop` | MIT (app/scripts) / GPL-2.0 (kernel patches) | Yes (Kotlin/Compose) | Patched `qcacld-3.0` `.ko` + `owly` | **Yes** (Magisk/KernelSU) | **No** | **Yes** (SM8750 Razr 60 Ultra ↔ `m2air` / iPhones) |
| `FeelLiao/mosey-bada` | **None** (research-only notice) | Yes (`priv-app` shim) | External `mosey_server` + `wonder.ko` | **Yes** (KernelSU + SELinux) | **No** | Indirect (targets external Bada/Mosey stack) |
| `BenItBuhner/AirDrop-for-Everything` | MIT | Skeleton (JNI/Compose) | None on Android (LAN only) | No (no AWDL) | **No** | Protocol derived from `omdrop`; repo tests are loopback/LAN |
| `seemoo-lab/opendrop` | GPL-3.0 | No (Python CLI) | None (expects `awdl0`) | Indirect (via `owl`) | **No** | **Yes** (historical macOS / Linux+`owl`) |
| `seemoo-lab/owl` | GPL-3.0 | No (C daemon) | Userspace AWDL (`libpcap`) | **Yes** (monitor mode) | **No** | **Yes** (USENIX/MobiCom papers, AR9280) |

---

## Note on the 2025–2026 Official Android Quick Share ↔ AirDrop Context

As of late 2026, Google has rolled out official Quick Share ↔ AirDrop interoperability to 70+ Android devices (starting with Pixel 10 in late 2025 and expanding to Samsung, OPPO, vivo, Xiaomi, etc. in 2026) using a privileged system Rust parsing layer and OEM Wi-Fi driver/firmware support. That is a **system-privileged** capability outside the third-party Android app sandbox. Per AeroLink project requirements, AeroLink **does not substitute Quick Share, LocalSend, QR codes, or LAN browser pages** for native AirDrop.

---

## Verification of Prompt Claims

| Claim | Verification Result |
|---|---|
| *AirDrop-for-Everything has an Android shell, but does not provide AWDL.* | **Confirmed.** `shells/android/README.md` explicitly states: *"No AWDL on Android. There is no AWDL driver, so this shell is LAN-only."* |
| *qualcomm-airdrop demonstrated Qualcomm AWDL interoperability but requires root and a compatible kernel driver.* | **Confirmed.** Verified on SM8750 / WCN7851 (`peach_v2`, Razr 60 Ultra) with RAM-loaded patched `qca_cld3_peach_v2.ko` + root (Magisk/KernelSU). |
| *mosey-bada also depends on privileged system components.* | **Confirmed.** Requires KernelSU overlay into `/odm` + `/system_ext`, custom `sepolicy.rule`, proprietary `mosey_server`/`libmosey_daemon_ffi.so`, `wonder.ko`, and `priv-app` system permissions. |
| *OpenDrop is useful for protocol research but is not a standalone Android AWDL solution.* | **Confirmed.** Python GPL-3.0 CLI expecting an existing `awdl0` interface. |

---

## Third-Party Licensing & Attribution Policy for AeroLink

- AeroLink's own Kotlin/Compose source code is clean-room original code.
- Protocol wire constants, DVZip/CPIO/plist conventions, and protocol quirks are informed by public specifications and MIT-licensed projects (`BenItBuhner/AirDrop-for-Everything`, `Th0rgal/qualcomm-airdrop`, `brentkearney/omdrop-plugin`).
- **Zero code is copied** from GPL-3.0 repositories (`seemoo-lab/opendrop`, `seemoo-lab/owl`), GPL-2.0 kernel patches (`qualcomm-airdrop/patches/0001*`, `0002*`), or unlicensed repositories (`FeelLiao/mosey-bada`).
- Apple, AirDrop, and AWDL are trademarks of Apple Inc. AeroLink is an independent interoperability project.
