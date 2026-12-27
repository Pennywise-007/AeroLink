package com.aerolink.discovery

import android.content.Context
import android.net.wifi.WifiManager
import com.aerolink.awdl.AwdlActiveSession
import com.aerolink.protocol.AirDropConstants
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.DatagramPacket
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

data class MdnsStatus(
    val isActive: Boolean = false,
    val interfaceName: String? = null,
    val instanceName: String? = null,
    val detail: String = "Inactive (waiting for AWDL interface)",
)

/**
 * Minimal RFC 6762 IPv6 multicast DNS responder announcing `_airdrop._tcp.local.`
 * strictly bound to a verified [AwdlActiveSession]. Never binds to LAN interfaces.
 */
class AirDropMdnsResponder(private val context: Context) : Closeable {
    private val _status = MutableStateFlow(MdnsStatus())
    val status: StateFlow<MdnsStatus> = _status.asStateFlow()

    private val running = AtomicBoolean(false)
    private var socket: MulticastSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var workerThread: Thread? = null
    private var announceThread: Thread? = null

    fun start(
        session: AwdlActiveSession,
        port: Int = AirDropConstants.AIRDROP_PORT,
        flags: Int = AirDropConstants.FLAGS_DEFAULT,
        hostnameLabel: String = "aerolink",
    ): Boolean {
        stop()
        val idHex = ByteArray(6).also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val instanceLabel = idHex
        val safeHost = hostnameLabel.lowercase().replace(Regex("[^a-z0-9-]"), "").ifBlank { "aerolink" }.take(32)
        val fqdnHost = "$safeHost.local."
        val serviceInstance = "$instanceLabel.${AirDropConstants.SERVICE_TYPE}"

        return runCatching {
            val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wifiMgr?.createMulticastLock("AeroLink-mDNS")?.apply {
                setReferenceCounted(false)
                acquire()
            }

            val groupAddr = InetAddress.getByName(MDNS_IPV6_GROUP) as Inet6Address
            val mSocket = MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(MDNS_PORT))
                joinGroup(InetSocketAddress(groupAddr, MDNS_PORT), session.networkInterface)
                networkInterface = session.networkInterface
                soTimeout = 1000
            }
            socket = mSocket
            running.set(true)

            val responseBytes = buildAnnouncementPacket(
                serviceInstance = serviceInstance,
                hostFqdn = fqdnHost,
                port = port,
                flags = flags,
                address = session.linkLocalAddress,
            )
            val dest = InetSocketAddress(groupAddr, MDNS_PORT)

            // Periodic announcement (mirrors qualcomm-airdrop owly re-announce behavior).
            announceThread = Thread({
                while (running.get()) {
                    runCatching {
                        mSocket.send(DatagramPacket(responseBytes, responseBytes.size, dest))
                    }
                    runCatching { Thread.sleep(3000L) }
                }
            }, "AeroLink-mDNS-Announce").apply {
                isDaemon = true
                start()
            }

            // Answer incoming PTR queries for _airdrop._tcp.local.
            workerThread = Thread({
                val buf = ByteArray(1500)
                while (running.get()) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        mSocket.receive(pkt)
                        if (isQueryForAirDrop(buf, pkt.length)) {
                            mSocket.send(DatagramPacket(responseBytes, responseBytes.size, dest))
                        }
                    } catch (_: Throwable) {
                        // Ignore timeout or transient receive error.
                    }
                }
            }, "AeroLink-mDNS-Rx").apply {
                isDaemon = true
                start()
            }

            _status.value = MdnsStatus(
                isActive = true,
                interfaceName = session.interfaceName,
                instanceName = serviceInstance,
                detail = "Announcing $serviceInstance on ${session.interfaceName} (:$port, flags=$flags)",
            )
            true
        }.getOrElse { e ->
            stop()
            _status.value = MdnsStatus(
                isActive = false,
                interfaceName = session.interfaceName,
                detail = "mDNS bind failed on ${session.interfaceName}: ${e.message}",
            )
            false
        }
    }

    fun stop() {
        running.set(false)
        runCatching { socket?.close() }
        socket = null
        workerThread = null
        announceThread = null
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
        _status.value = MdnsStatus(isActive = false, detail = "Inactive (waiting for AWDL interface)")
    }

    override fun close() = stop()

    companion object {
        const val MDNS_IPV6_GROUP = "ff02::fb"
        const val MDNS_PORT = 5353
        private const val TYPE_PTR = 12
        private const val TYPE_TXT = 16
        private const val TYPE_AAAA = 28
        private const val TYPE_SRV = 33
        private const val CLASS_IN = 1
        private const val CLASS_FLUSH = 0x8001

        fun buildAnnouncementPacket(
            serviceInstance: String,
            hostFqdn: String,
            port: Int,
            flags: Int,
            address: Inet6Address,
        ): ByteArray {
            val out = ByteArrayOutputStream(512)
            // DNS Header: ID=0, Flags=0x8400 (QR=1, AA=1), QDCOUNT=0, ANCOUNT=4, NS=0, AR=0
            writeU16(out, 0)
            writeU16(out, 0x8400)
            writeU16(out, 0)
            writeU16(out, 4)
            writeU16(out, 0)
            writeU16(out, 0)

            // 1. PTR _airdrop._tcp.local. -> serviceInstance
            val ptrRdata = encodeDnsName(serviceInstance)
            writeRecord(out, AirDropConstants.SERVICE_TYPE, TYPE_PTR, CLASS_IN, 120, ptrRdata)

            // 2. SRV serviceInstance -> hostFqdn:port
            val srvOut = ByteArrayOutputStream()
            writeU16(srvOut, 0) // priority
            writeU16(srvOut, 0) // weight
            writeU16(srvOut, port)
            srvOut.write(encodeDnsName(hostFqdn))
            writeRecord(out, serviceInstance, TYPE_SRV, CLASS_FLUSH, 120, srvOut.toByteArray())

            // 3. TXT serviceInstance -> flags=<flags>
            val txtEntry = "flags=$flags".toByteArray(StandardCharsets.US_ASCII)
            val txtRdata = byteArrayOf(txtEntry.size.toByte()) + txtEntry
            writeRecord(out, serviceInstance, TYPE_TXT, CLASS_FLUSH, 120, txtRdata)

            // 4. AAAA hostFqdn -> link-local IPv6
            writeRecord(out, hostFqdn, TYPE_AAAA, CLASS_FLUSH, 120, address.address)

            return out.toByteArray()
        }

        internal fun isQueryForAirDrop(buf: ByteArray, len: Int): Boolean {
            if (len < 12) return false
            val flags = ((buf[2].toInt() and 0xFF) shl 8) or (buf[3].toInt() and 0xFF)
            if ((flags and 0x8000) != 0) return false // ignore responses
            val marker = "_airdrop".toByteArray(StandardCharsets.US_ASCII)
            val slice = buf.copyOfRange(12, len)
            outer@ for (i in 0..slice.size - marker.size) {
                for (j in marker.indices) {
                    if ((slice[i + j].toInt() or 0x20) != (marker[j].toInt() or 0x20)) continue@outer
                }
                return true
            }
            return false
        }

        private fun writeRecord(
            out: ByteArrayOutputStream,
            name: String,
            type: Int,
            cls: Int,
            ttl: Int,
            rdata: ByteArray,
        ) {
            out.write(encodeDnsName(name))
            writeU16(out, type)
            writeU16(out, cls)
            writeU32(out, ttl)
            writeU16(out, rdata.size)
            out.write(rdata)
        }

        private fun encodeDnsName(fqdn: String): ByteArray {
            val out = ByteArrayOutputStream()
            for (label in fqdn.trimEnd('.').split('.')) {
                if (label.isEmpty()) continue
                val bytes = label.toByteArray(StandardCharsets.UTF_8)
                out.write(bytes.size.coerceAtMost(63))
                out.write(bytes, 0, bytes.size.coerceAtMost(63))
            }
            out.write(0)
            return out.toByteArray()
        }

        private fun writeU16(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }

        private fun writeU32(out: ByteArrayOutputStream, v: Int) {
            out.write((v ushr 24) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write(v and 0xFF)
        }
    }
}
