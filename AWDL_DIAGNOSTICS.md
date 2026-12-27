# AeroLink — AWDL Feasibility & Diagnostics Report

## Target Device Profile

| Field | Expected / Public Spec | Verification Status |
|---|---|---|
| **Model** | iQOO Neo 11 (China variant, `V2520A`) | **Pending on-device ADB verification** (no device connected in build VM) |
| **SoC** | Qualcomm Snapdragon 8 Elite (`SM8750` / `sun`) | Public spec confirmed; verify `ro.soc.model` on device |
| **Wi-Fi Platform** | Qualcomm FastConnect 7900 / WCN7851 family (`peach_v2`, Wi-Fi 7, BT 6.0) | Typical for SM8750; **verify exact chip/module (`qca_cld3_peach_v2.ko` vs variant) on device** |
| **OS / Skin** | OriginOS 6 (Android 16, API 36) | Public spec confirmed for CN release; verify `ro.build.version.release` & `sdk` |
| **Kernel** | Likely GKI `6.6.x-android15/16` (typical SM8750) | **Unverified — read `uname -a` on device** |
| **ABI** | `arm64-v8a` | Confirmed for SM8750 |
| **Privilege State** | **NOT ROOTED**, bootloader assumed locked, stock firmware | Hard project constraint |
| **Sender Device** | iPhone XS (exact iOS version to be detected during physical testing) | Pending physical test |

> **Important:** This build environment has **no physical iQOO Neo 11 attached** (`adb devices` returned empty). No hardware claim below is marked "verified on device." AeroLink's built-in **Diagnostics** screen and the read-only ADB checklist at the bottom of this file must be run on the actual phone to record ground-truth values.

---

## Core Engineering Question

> *Can a normal, unrooted Android APK on stock OriginOS 6 (iQOO Neo 11, SM8750) establish a working **AWDL** (Apple Wireless Direct Link) interface so an iPhone XS sees it under **Share → AirDrop**?*

### Honest Answer: **NO — Not Without Privileged Kernel/System Access**

Under Android's security model and stock Qualcomm `qcacld-3.0` behavior on SM8750/WCN7851, **an unprivileged, unrooted third-party APK cannot bring up native AWDL**. The blockers are enforced simultaneously at **four independent layers**:

### 1. Android Application Sandbox & Linux Capabilities
A normal APK installed via APK/ADB runs under a dedicated `untrusted_app` UID with:
- **No `CAP_NET_ADMIN`** — cannot create/destroy virtual Wi-Fi interfaces (`monitor`, `NDI`, `awdlmon0`, `/dev/net/tun` without VPN service abuse — and VPN TUN cannot inject 802.11 frames), cannot modify IPv6 neighbor tables or policy routing (`ip -6 rule`).
- **No `CAP_NET_RAW`** — cannot open `AF_PACKET` raw sockets to transmit/receive 802.11 Action frames (`00:17:f2`) or radiotap frames.
- **No `nl80211` / generic netlink control** — blocked by SELinux (`neverallow` rules in `untrusted_app`).
- **No `insmod` / kernel module loading** — blocked by SELinux and missing `CAP_SYS_MODULE`.
- **No access to restricted system Wi-Fi APIs** — `MANAGE_WIFI_INTERFACES`, `LOCAL_MAC_ADDRESS`, `NETWORK_FACTORY`, `CONNECTIVITY_USE_RESTRICTED_NETWORKS`, and `BLUETOOTH_PRIVILEGED` are `signature|privileged` permissions denied to third-party apps.

### 2. Stock Qualcomm `qcacld-3.0` Driver Restrictions (SM8750 / WCN7851)
Based on verified hardware testing of the same SoC/Wi-Fi platform (`SM8750` / `WCN7851` `peach_v2`, `qca_cld3_peach_v2.ko` `5.2.1.114E`) documented in `Th0rgal/qualcomm-airdrop`:
- **Vendor OUI Blocking:** Stock `qcacld-3.0` blocks vendor-specific Apple AWDL `00:17:f2` Action frames (PSF / MIF) in host `cfg80211_mgmt_tx`.
- **No Unassociated QoS Data TX:** Standard Android Wi-Fi APIs only expose associated infrastructure STA, SoftAP, Wi-Fi Direct (P2P), and Wi-Fi Aware (NAN). None expose unassociated `FC=0x0088` QoS Data with BSSID `00:25:00:ff:94:73` and LLC/SNAP `aa:aa:03:00:17:f2:08:00`.
- **No Hardware ACK Filter Control:** Without kernel-driver access to `WMI_VDEV_ADD_MAC_ADDR_TO_RX_FILTER_CMDID`, the WCN7851 radio will not emit hardware 802.11 ACKs for our spoofed AWDL link MAC (`02:17:f2:...`).
- **No Concurrent Monitor Vdev Exposure:** Stock Android never exposes an `ARPHRD_IEEE80211_RADIOTAP` concurrent monitor interface to apps.
- **Note on Firmware:** Crucially, `qualcomm-airdrop` proved the **stock WCN7851 firmware itself IS physically capable** of transmitting/receiving AWDL frames concurrently with `wlan0` (cross-band DBS) — the barrier is the **stock kernel driver & Android privilege boundary**, not silicon capability.

### 3. Why Wi-Fi Aware (NAN) and Wi-Fi Direct (P2P) Are Not AWDL
- **Wi-Fi Direct (P2P)** uses group owner negotiation, WPS/WPA2 4-way handshake, and `p2p0`. Apple iOS does not use Wi-Fi Direct for AirDrop.
- **Wi-Fi Aware (NAN)** uses the Wi-Fi Alliance NAN cluster spec (`51:6f:9a` OUI, SDF frames). Although `qualcomm-airdrop` borrows a `WMI_VDEV_TYPE_NDI=7` firmware vdev internally inside a patched kernel driver as a carrier for raw TX + self-peer HW ACKs, Android's public `WifiAwareManager` API cannot send Apple `00:17:f2` AWDL Action frames, set the AWDL BSSID, or disable WPA/SAE security.

### 4. Status of System-Level `mosey` / Quick Share–AirDrop Bridge on OriginOS 6
- In 2026, Google and OEMs expanded system-level AirDrop interoperability via Quick Share on selected Android devices (requiring privileged `com.google.android.mosey` / `wonder.ko` or OEM-equivalent components).
- **On stock unrooted iQOO Neo 11 (China OriginOS 6):** It is **unverified** whether vivo ships `mosey_service`, `wonder.ko`, or an equivalent system AirDrop driver on CN OriginOS 6 (`V2520A`). Even if present in the firmware, **third-party apps cannot bind to privileged `BLUETOOTH_PRIVILEGED`/`MANAGE_WIFI_INTERFACES` services or claim the AirDrop radio interface**.
- AeroLink's `StockUnrootedProbeBackend` passively inspects the device for `awdl*`, `mosey*`, and `wonder*` network interfaces, Wi-Fi Aware feature flag, `com.google.android.mosey` package presence, and readable `/sys/module` / `/proc/version` entries — purely read-only, zero root, zero risk to normal Wi-Fi.

---

## What **DOES** Work Without Root on Stock OriginOS 6

| Capability | Unrooted Stock OriginOS 6 | Notes |
|---|---|---|
| **Apple Continuity BLE Wake Advertisement** (`0x004C`, type `0x05`) | **Yes** (with `BLUETOOTH_ADVERTISE` permission) | Public `BluetoothLeAdvertiser` API allows sending manufacturer-specific data `0x004C` with the 20-byte Continuity AirDrop TLV (`05 12 ...`). Wakes nearby iPhone XS AWDL radio, though without an AWDL receiver on the phone, the iPhone will not see the Android phone in Share → AirDrop. |
| **Full AirDrop Protocol Engine** (`/Discover`, `/Ask`, `/Upload`, bplist00, DVZip, CPIO, TLS) | **Yes** (userspace) | Pure Kotlin/JVM implementation ready to bind directly to an `awdl0` interface the instant one is available. Unit-tested over TLS loopback. |
| **mDNS `_airdrop._tcp.local.` Responder** | **Only on an existing multicast-capable IPv6 interface** | Cannot register itself on `awdl0` unless `awdl0` exists. Never falsely claims LAN mDNS equals AirDrop discoverability. |
| **Hardware/Firmware/Interface Diagnostics** | **Yes** (read-only) | Reports exact SoC, Android SDK/release, Wi-Fi/BLE flags, active network interfaces, `awdl0`/`mosey0` presence, and `BLUETOOTH_ADVERTISE` / notification / storage permission states. |
| **Safe Incoming File Consent, Storage & Notification Pipeline** | **Yes** | MediaStore `Downloads/AeroLink`, filename sanitization, duplicate avoidance, size budget, explicit Accept/Decline dialog & notification. |
| **AWDL Link Layer (`awdl0`)** | **NO (blocked)** | Requires privileged driver/OS layer (`qcacld-3.0` patch + root, `wonder.ko`/`mosey`, or official OEM OS exposure). |

---

## Strict Compliance Statement

AeroLink **does NOT**:
- Root the device or request `su`.
- Unlock the bootloader.
- Flash kernels, vendor images, or firmware.
- Install Magisk or KernelSU.
- Modify `/vendor`, `/vendor_dlkm`, or `/system`.
- Create a fake/loopback `awdl0` interface or claim LAN discovery equals native AWDL/AirDrop.
- Risk normal `wlan0` Wi-Fi connectivity.

---

## Safe Read-Only ADB Verification Commands (Run on Your iQOO Neo 11)

No root is required for these read-only checks. Run them from a computer with USB debugging enabled and record the output:

```bash
# 1. Device, SoC, OS, Android version, and build fingerprint
adb shell 'for p in ro.product.model ro.product.device ro.soc.manufacturer ro.soc.model ro.board.platform ro.hardware ro.build.version.release ro.build.version.sdk ro.vivo.os.version ro.vivo.os.build.display.id ro.build.fingerprint; do printf "%s=%s\n" "$p" "$(getprop "$p")"; done'

# 2. Kernel version (unrooted readable)
adb shell uname -a

# 3. Network interfaces and IPv6 link-local addresses
adb shell ip -br link
adb shell ip -br addr

# 4. Wi-Fi features and driver hints (read-only)
adb shell pm list features | grep -iE "wifi|bluetooth"
adb shell dumpsys wifi | grep -iE "chip|driver|firmware|softap|aware|p2p|country|wcn|fastconnect|qca" | head -n 40

# 5. Check whether Google/OEM Mosey / AirDrop bridge components exist (read-only)
adb shell pm list packages | grep -iE "mosey|airdrop|wonder|quickshare|nearby|share"
adb shell ls -la /sys/module/ 2>/dev/null | grep -iE "qca|wlan|cnss|wonder|mosey|peach|kiwi"
adb shell service list | grep -iE "mosey|airdrop|wonder|wifi|bluetooth"

# 6. Check Bluetooth LE advertising support
adb shell dumpsys bluetooth_manager | grep -iE "le|advertis|ext|multi|chip|vendor|version" | head -n 30

# 7. (Expected failure on unrooted stock — confirms sandbox restriction)
adb shell ls /proc/config.gz /vendor/lib/modules/ 2>&1 | head -n 20
```

### How to Interpret Results
- If `qca_cld3_peach_v2` appears in `/sys/module/` or `dumpsys wifi`, the Neo 11 indeed uses the WCN7851 / FastConnect 7900 `peach_v2` driver family (same family as Motorola Razr 60 Ultra & Xiaomi 15).
- If `awdl0` / `mosey0` / `wonder0` appears in `ip -br link`, AeroLink's `SystemAwdlInterfaceBackend` can attempt to bind to it directly.
- If `com.google.android.mosey` appears in `pm list packages` or `service list`, record its version and whether OriginOS 6 provides system-level AirDrop through Quick Share; note that third-party apps still cannot hijack privileged `IMoseyService` permissions without system signatures/root.
- If none of those appear (the expected result on stock unrooted CN OriginOS 6), AWDL remains **blocked at the OS/driver boundary** — AeroLink will honestly display **AWDL Backend: Blocked (unrooted stock OS)** in both the main screen and Diagnostics screen.

---

## Future Backend Integration Paths (Outside Unrooted Stock Scope)

Because AeroLink abstracts the link layer behind the `AwdlBackend` interface, the app can gain real native AirDrop receiving **without rewriting the UI, service, storage, or protocol modules** if any of these become available later:

1. **System-Provided `awdl0` Interface:** If a future OS update exposes an `awdl0` IPv6 link-local interface usable by apps, `SystemAwdlInterfaceBackend` detects and binds to it automatically.
2. **External `owly` / `qualcomm-airdrop` Privileged Daemon (User-Supplied, Separate from AeroLink):** On a separate rooted test device with an ABI-matched `qca_cld3_*.ko`, an external daemon exposing `awdl0` or a local UNIX control socket can plug into `ExternalSocketAwdlBackend` (stub contract documented in `ARCHITECTURE.md`).
3. **Official OEM / Android Framework Interop API:** If Google or vivo ever opens a public third-party Android API for AirDrop/AWDL discovery and transfer.
