package com.aerolink.awdl

import java.net.Inet6Address
import java.net.NetworkInterface

enum class AwdlAvailability {
    /** A real OS-level AWDL interface (e.g., awdl0 / mosey0 / wonder0) is UP with IPv6 link-local. */
    OPERATIONAL,

    /** An AWDL-named interface exists on the OS but lacks UP state, multicast, or link-local IPv6. */
    INTERFACE_DEGRADED,

    /** Stock unrooted firmware / sandbox blocks AWDL creation and no system AWDL interface exists. */
    BLOCKED_UNROOTED_STOCK,
}

data class InterfaceSummary(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val supportsMulticast: Boolean,
    val linkLocalIpv6: String?,
    val isAwdlCandidate: Boolean,
)

data class HardwareProbeResult(
    val model: String,
    val device: String,
    val manufacturer: String,
    val socModel: String,
    val boardPlatform: String,
    val hardware: String,
    val androidRelease: String,
    val sdkInt: Int,
    val abiList: List<String>,
    val kernelVersion: String,
    val hasWifiFeature: Boolean,
    val hasWifiDirectFeature: Boolean,
    val hasWifiAwareFeature: Boolean,
    val hasBleFeature: Boolean,
    val hasBleAdvertisingHardware: Boolean,
    val readableWlanModules: List<String>,
    val moseyPackagePresent: Boolean,
    val detectedDriverHint: String,
    val interfaces: List<InterfaceSummary>,
    val awdlInterface: InterfaceSummary?,
    val availability: AwdlAvailability,
    val blockerReason: String?,
)

data class AwdlActiveSession(
    val backendId: String,
    val interfaceName: String,
    val networkInterface: NetworkInterface,
    val linkLocalAddress: Inet6Address,
)

sealed interface AwdlStartResult {
    data class Ready(val session: AwdlActiveSession) : AwdlStartResult
    data class Unavailable(val availability: AwdlAvailability, val reason: String) : AwdlStartResult
}

/**
 * Replaceable wireless link-layer contract.
 * Swap in a future system API or privileged external backend without changing UI or protocol code.
 */
interface AwdlBackend {
    val backendId: String
    val displayName: String

    fun probe(): HardwareProbeResult
    fun start(): AwdlStartResult
    fun stop()
}

/**
 * Extension contract for a future external privileged AWDL daemon (e.g. `owly` from
 * `qualcomm-airdrop` running in a separate authorized root environment) exposing either
 * a real kernel/TAP `awdl0` interface or an authenticated local control socket.
 *
 * AeroLink ships NO root exploits, kernel modules, or `su` execution calls.
 */
object ExternalBackendContract {
    const val PREFERRED_INTERFACE_PREFIX_AWDL = "awdl"
    const val PREFERRED_INTERFACE_PREFIX_MOSEY = "mosey"
    const val PREFERRED_INTERFACE_PREFIX_WONDER = "wonder"
    const val DEFAULT_CONTROL_SOCKET_NAME = "aerolink_awdl.sock"

    val KNOWN_AWDL_INTERFACE_PREFIXES = listOf(
        PREFERRED_INTERFACE_PREFIX_AWDL,
        PREFERRED_INTERFACE_PREFIX_MOSEY,
        PREFERRED_INTERFACE_PREFIX_WONDER,
    )

    fun isAwdlInterfaceName(name: String): Boolean {
        val lower = name.lowercase()
        return KNOWN_AWDL_INTERFACE_PREFIXES.any { lower.startsWith(it) }
    }
}
