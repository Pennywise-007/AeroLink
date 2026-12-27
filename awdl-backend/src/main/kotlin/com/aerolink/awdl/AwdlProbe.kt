package com.aerolink.awdl

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Read-only hardware, driver, interface, and AWDL feasibility probe for unrooted Android.
 * Never requests root, never runs `su`, never alters network state, and never fakes AWDL.
 */
class AwdlProbe(private val context: Context) {

    fun run(): HardwareProbeResult {
        val pm = context.packageManager
        val hasWifi = pm.hasSystemFeature(PackageManager.FEATURE_WIFI)
        val hasWifiDirect = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)
        val hasWifiAware = pm.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)
        val hasBle = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

        val btAdapter = runCatching {
            (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        }.getOrNull()
        val hasBleAdvHardware = hasBle && (btAdapter?.isMultipleAdvertisementSupported == true || btAdapter?.bluetoothLeAdvertiser != null)

        val kernelVersion = readFirstLine("/proc/version") ?: System.getProperty("os.version").orEmpty()
        val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.orEmpty()
        } else {
            readSystemProperty("ro.soc.model")
        }
        val boardPlatform = readSystemProperty("ro.board.platform")
        val readableModules = scanReadableWlanModules()
        val moseyPresent = isPackageInstalled(pm, "com.google.android.mosey") ||
            isPackageInstalled(pm, "com.google.android.mosey.shim")

        val driverHint = detectDriverHint(socModel, boardPlatform, readableModules)
        val interfaces = enumerateInterfaces()
        val awdlCandidate = interfaces.firstOrNull { it.isAwdlCandidate }

        val (availability, blocker) = when {
            awdlCandidate != null &&
                awdlCandidate.isUp &&
                !awdlCandidate.isLoopback &&
                awdlCandidate.supportsMulticast &&
                awdlCandidate.linkLocalIpv6 != null -> {
                AwdlAvailability.OPERATIONAL to null
            }
            awdlCandidate != null -> {
                val missing = buildList {
                    if (!awdlCandidate.isUp) add("interface is down")
                    if (!awdlCandidate.supportsMulticast) add("multicast disabled")
                    if (awdlCandidate.linkLocalIpv6 == null) add("missing link-local IPv6 address")
                }.joinToString(", ")
                AwdlAvailability.INTERFACE_DEGRADED to
                    "Detected ${awdlCandidate.name} but it is not ready ($missing)."
            }
            else -> {
                AwdlAvailability.BLOCKED_UNROOTED_STOCK to buildString {
                    append("No OS-exposed AWDL interface (awdl0/mosey0/wonder0) found. ")
                    append("Stock unrooted Android blocks raw 802.11 Action (00:17:f2) TX, ")
                    append("unassociated QoS Data TX, AF_PACKET sockets, and qcacld-3.0 driver access.")
                    if (moseyPresent) {
                        append(" Package com.google.android.mosey is present, but privileged system APIs are unavailable to third-party apps.")
                    }
                }
            }
        }

        return HardwareProbeResult(
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            manufacturer = Build.MANUFACTURER.orEmpty(),
            socModel = socModel.ifBlank { "Unknown" },
            boardPlatform = boardPlatform.ifBlank { "Unknown" },
            hardware = Build.HARDWARE.orEmpty(),
            androidRelease = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            abiList = Build.SUPPORTED_ABIS.toList(),
            kernelVersion = kernelVersion.ifBlank { "Unreadable" },
            hasWifiFeature = hasWifi,
            hasWifiDirectFeature = hasWifiDirect,
            hasWifiAwareFeature = hasWifiAware,
            hasBleFeature = hasBle,
            hasBleAdvertisingHardware = hasBleAdvHardware,
            readableWlanModules = readableModules,
            moseyPackagePresent = moseyPresent,
            detectedDriverHint = driverHint,
            interfaces = interfaces,
            awdlInterface = awdlCandidate,
            availability = availability,
            blockerReason = blocker,
        )
    }

    private fun enumerateInterfaces(): List<InterfaceSummary> {
        return runCatching {
            val ifaces = Collections.list(NetworkInterface.getNetworkInterfaces() ?: return emptyList())
            ifaces.map { iface ->
                val v6LinkLocal = Collections.list(iface.inetAddresses)
                    .filterIsInstance<Inet6Address>()
                    .firstOrNull { it.isLinkLocalAddress }
                    ?.hostAddress
                InterfaceSummary(
                    name = iface.name,
                    isUp = runCatching { iface.isUp }.getOrDefault(false),
                    isLoopback = runCatching { iface.isLoopback }.getOrDefault(false),
                    supportsMulticast = runCatching { iface.supportsMulticast() }.getOrDefault(false),
                    linkLocalIpv6 = v6LinkLocal,
                    isAwdlCandidate = ExternalBackendContract.isAwdlInterfaceName(iface.name),
                )
            }.sortedBy { it.name }
        }.getOrDefault(emptyList())
    }

    private fun scanReadableWlanModules(): List<String> {
        val dir = File("/sys/module")
        val entries = runCatching { dir.list() }.getOrNull() ?: return emptyList()
        val keywords = listOf("qca", "wlan", "cnss", "peach", "kiwi", "wonder", "mosey", "cfg80211")
        return entries
            .filter { name -> keywords.any { kw -> name.contains(kw, ignoreCase = true) } }
            .sorted()
    }

    private fun detectDriverHint(soc: String, board: String, modules: List<String>): String {
        val peachMod = modules.firstOrNull { it.contains("peach", ignoreCase = true) }
        val qcaMod = modules.firstOrNull { it.startsWith("qca_cld", ignoreCase = true) }
        return when {
            peachMod != null -> "Qualcomm qcacld-3.0 ($peachMod / WCN7851 family)"
            qcaMod != null -> "Qualcomm qcacld-3.0 ($qcaMod)"
            modules.any { it.contains("wonder", ignoreCase = true) } -> "Qualcomm wonder.ko detected"
            soc.contains("SM8750", ignoreCase = true) || board.equals("sun", ignoreCase = true) ->
                "Snapdragon 8 Elite (SM8750) — expected qcacld-3.0 / WCN7851 family (/sys/module restricted or unreadable)"
            else -> if (modules.isNotEmpty()) {
                "WLAN modules: ${modules.joinToString(", ")}"
            } else {
                "Kernel module directory restricted by Android SELinux (unrooted)"
            }
        }
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean =
        runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, 0)
            true
        }.getOrDefault(false)

    private fun readFirstLine(path: String): String? =
        runCatching { File(path).bufferedReader().use { it.readLine()?.trim() } }.getOrNull()

    private fun readSystemProperty(key: String): String =
        runCatching {
            val clazz = Class.forName("android.os.SystemProperties")
            val get = clazz.getMethod("get", String::class.java, String::class.java)
            get.invoke(null, key, "") as? String
        }.getOrNull().orEmpty()
}
