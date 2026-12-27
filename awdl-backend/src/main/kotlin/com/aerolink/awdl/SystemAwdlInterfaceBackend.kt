package com.aerolink.awdl

import android.content.Context
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.Collections

/**
 * Default unrooted AeroLink backend.
 * Checks whether the host OS already exposes a genuine, operational AWDL interface
 * (`awdl0`, `mosey0`, or `wonder0`) with multicast and link-local IPv6.
 *
 * If none exists (expected on stock unrooted OriginOS 6), it returns an honest
 * [AwdlStartResult.Unavailable] explaining the exact OS/driver blocker rather than
 * faking an interface or substituting LAN/Wi-Fi Direct.
 */
class SystemAwdlInterfaceBackend(
    context: Context,
) : AwdlBackend {

    private val probe = AwdlProbe(context.applicationContext)

    @Volatile
    private var activeSession: AwdlActiveSession? = null

    override val backendId: String = "system-awdl-iface"
    override val displayName: String = "System AWDL Interface Probe"

    override fun probe(): HardwareProbeResult = probe.run()

    override fun start(): AwdlStartResult {
        val result = probe.run()
        if (result.availability != AwdlAvailability.OPERATIONAL) {
            activeSession = null
            return AwdlStartResult.Unavailable(
                availability = result.availability,
                reason = result.blockerReason ?: "No operational AWDL interface available",
            )
        }

        val candidate = result.awdlInterface
            ?: return AwdlStartResult.Unavailable(
                AwdlAvailability.BLOCKED_UNROOTED_STOCK,
                "No AWDL interface detected",
            )

        return runCatching {
            val netIf = NetworkInterface.getByName(candidate.name)
                ?: throw IllegalStateException("Interface ${candidate.name} disappeared")
            if (!netIf.isUp || netIf.isLoopback || !netIf.supportsMulticast()) {
                throw IllegalStateException("Interface ${candidate.name} failed readiness verification")
            }
            val linkLocal = Collections.list(netIf.inetAddresses)
                .filterIsInstance<Inet6Address>()
                .firstOrNull { it.isLinkLocalAddress }
                ?: throw IllegalStateException("Interface ${candidate.name} has no link-local IPv6 address")

            val session = AwdlActiveSession(
                backendId = backendId,
                interfaceName = candidate.name,
                networkInterface = netIf,
                linkLocalAddress = linkLocal,
            )
            activeSession = session
            AwdlStartResult.Ready(session)
        }.getOrElse { e ->
            activeSession = null
            AwdlStartResult.Unavailable(
                availability = AwdlAvailability.INTERFACE_DEGRADED,
                reason = "Failed to bind ${candidate.name}: ${e.message}",
            )
        }
    }

    override fun stop() {
        activeSession = null
    }
}
