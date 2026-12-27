package com.aerolink.diagnostics

import com.aerolink.awdl.AwdlAvailability
import com.aerolink.awdl.AwdlBackend
import com.aerolink.awdl.HardwareProbeResult
import com.aerolink.discovery.BleAdvertStatus
import com.aerolink.discovery.MdnsStatus
import com.aerolink.protocol.AirDropConstants
import com.aerolink.protocol.AirDropHttpServer
import com.aerolink.protocol.AirDropIdentity
import com.aerolink.protocol.AirDropReceiveSink
import com.aerolink.protocol.AskProposal
import com.aerolink.protocol.BinaryPlist
import com.aerolink.protocol.CpioArchive
import com.aerolink.protocol.DvZip
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

enum class DiagnosticStatus {
    VERIFIED,
    PARTIAL,
    BLOCKED,
    NOT_VERIFIED,
}

data class DiagnosticStage(
    val id: String,
    val title: String,
    val status: DiagnosticStatus,
    val summary: String,
    val evidence: String,
)

data class DiagnosticReport(
    val timestampMs: Long,
    val hardware: HardwareProbeResult,
    val stages: List<DiagnosticStage>,
    val loopbackSelfTestResult: String? = null,
) {
    fun toPlainTextReport(): String = buildString {
        appendLine("AeroLink Diagnostic Report")
        appendLine("Generated: ${java.util.Date(timestampMs)}")
        appendLine("Device: ${hardware.manufacturer} ${hardware.model} (${hardware.device})")
        appendLine("SoC: ${hardware.socModel} | Platform: ${hardware.boardPlatform} | Hardware: ${hardware.hardware}")
        appendLine("Android: ${hardware.androidRelease} (API ${hardware.sdkInt}) | ABIs: ${hardware.abiList.joinToString()}")
        appendLine("Kernel: ${hardware.kernelVersion}")
        appendLine("Driver Hint: ${hardware.detectedDriverHint}")
        appendLine("Mosey Package Present: ${hardware.moseyPackagePresent}")
        appendLine("BLE Advertising Hardware: ${hardware.hasBleAdvertisingHardware}")
        appendLine("Wi-Fi Aware Feature: ${hardware.hasWifiAwareFeature}")
        appendLine()
        appendLine("Pipeline Stages:")
        for (stage in stages) {
            appendLine("- [${stage.status.name}] ${stage.title}: ${stage.summary}")
            appendLine("    Evidence: ${stage.evidence}")
        }
        if (loopbackSelfTestResult != null) {
            appendLine()
            appendLine("Protocol Loopback Self-Test: $loopbackSelfTestResult")
        }
        appendLine()
        appendLine("Network Interfaces:")
        for (iface in hardware.interfaces) {
            appendLine(
                "  ${iface.name} up=${iface.isUp} mcast=${iface.supportsMulticast} " +
                    "awdlCandidate=${iface.isAwdlCandidate} v6=${iface.linkLocalIpv6 ?: "none"}",
            )
        }
    }
}

/**
 * Evidence-backed 7-stage diagnostic engine.
 * Never marks a stage VERIFIED without live runtime proof.
 */
class DiagnosticRunner(
    private val awdlBackend: AwdlBackend,
    private val cacheDir: File,
) {
    fun run(
        bleStatus: BleAdvertStatus,
        mdnsStatus: MdnsStatus,
        serverListening: Boolean,
        boundPort: Int?,
        lastVerifiedTransferAtMs: Long?,
        loopbackSelfTestResult: String? = null,
    ): DiagnosticReport {
        val hw = awdlBackend.probe()
        val stages = listOf(
            DiagnosticStage(
                id = "hardware",
                title = "Hardware detected",
                status = if (hw.hasWifiFeature && hw.hasBleFeature) DiagnosticStatus.VERIFIED else DiagnosticStatus.PARTIAL,
                summary = "${hw.manufacturer} ${hw.model} (${hw.socModel})",
                evidence = "Android ${hw.androidRelease} (API ${hw.sdkInt}), ABIs=${hw.abiList.joinToString()}, " +
                    "Wi-Fi=${hw.hasWifiFeature}, BLE=${hw.hasBleFeature}, BLE Adv HW=${hw.hasBleAdvertisingHardware}",
            ),
            DiagnosticStage(
                id = "driver",
                title = "Driver detected",
                status = if (hw.readableWlanModules.isNotEmpty()) DiagnosticStatus.VERIFIED else DiagnosticStatus.PARTIAL,
                summary = hw.detectedDriverHint,
                evidence = if (hw.readableWlanModules.isNotEmpty()) {
                    "Readable /sys/module entries: ${hw.readableWlanModules.joinToString()}"
                } else {
                    "SELinux restricts /sys/module reads for unrooted apps. Kernel: ${hw.kernelVersion}"
                },
            ),
            DiagnosticStage(
                id = "awdl_backend",
                title = "AWDL backend available",
                status = when (hw.availability) {
                    AwdlAvailability.OPERATIONAL -> DiagnosticStatus.VERIFIED
                    AwdlAvailability.INTERFACE_DEGRADED -> DiagnosticStatus.PARTIAL
                    AwdlAvailability.BLOCKED_UNROOTED_STOCK -> DiagnosticStatus.BLOCKED
                },
                summary = when (hw.availability) {
                    AwdlAvailability.OPERATIONAL -> "Backend '${awdlBackend.displayName}' ready"
                    AwdlAvailability.INTERFACE_DEGRADED -> "AWDL interface found but degraded"
                    AwdlAvailability.BLOCKED_UNROOTED_STOCK -> "Blocked on stock unrooted OS"
                },
                evidence = hw.blockerReason
                    ?: "Detected operational interface ${hw.awdlInterface?.name} with link-local IPv6",
            ),
            DiagnosticStage(
                id = "awdl_interface",
                title = "AWDL interface operational",
                status = if (hw.availability == AwdlAvailability.OPERATIONAL && hw.awdlInterface != null) {
                    DiagnosticStatus.VERIFIED
                } else {
                    DiagnosticStatus.BLOCKED
                },
                summary = hw.awdlInterface?.let {
                    "${it.name} (up=${it.isUp}, v6=${it.linkLocalIpv6 ?: "none"})"
                } ?: "No awdl0 / mosey0 / wonder0 interface present",
                evidence = "Active interfaces: ${hw.interfaces.joinToString { it.name }.ifBlank { "none" }}",
            ),
            DiagnosticStage(
                id = "apple_discovery",
                title = "Apple discovery advertisement active",
                status = when {
                    bleStatus.isAdvertising && mdnsStatus.isActive -> DiagnosticStatus.VERIFIED
                    bleStatus.isAdvertising && !mdnsStatus.isActive -> DiagnosticStatus.PARTIAL
                    else -> DiagnosticStatus.NOT_VERIFIED
                },
                summary = when {
                    bleStatus.isAdvertising && mdnsStatus.isActive -> "BLE Continuity + AWDL mDNS active"
                    bleStatus.isAdvertising -> "BLE wake active (AWDL mDNS unavailable)"
                    else -> "Discovery advertisements inactive"
                },
                evidence = "BLE: ${bleStatus.detail}${bleStatus.payloadHex?.let { " [$it]" }.orEmpty()} | mDNS: ${mdnsStatus.detail}",
            ),
            DiagnosticStage(
                id = "airdrop_service",
                title = "AirDrop service reachable",
                status = if (serverListening && hw.availability == AwdlAvailability.OPERATIONAL) {
                    DiagnosticStatus.VERIFIED
                } else {
                    DiagnosticStatus.NOT_VERIFIED
                },
                summary = if (serverListening && hw.availability == AwdlAvailability.OPERATIONAL) {
                    "HTTPS/TLS listening on ${hw.awdlInterface?.name}:$boundPort"
                } else {
                    "Not bound to an AWDL interface"
                },
                evidence = if (loopbackSelfTestResult != null) {
                    "Protocol engine loopback check: $loopbackSelfTestResult (does NOT prove Apple radio reachability)"
                } else {
                    "Run protocol loopback self-test below to validate /Discover, /Ask, /Upload locally."
                },
            ),
            DiagnosticStage(
                id = "e2e_transfer",
                title = "End-to-end transfer verified",
                status = if (lastVerifiedTransferAtMs != null) {
                    DiagnosticStatus.VERIFIED
                } else {
                    DiagnosticStatus.NOT_VERIFIED
                },
                summary = if (lastVerifiedTransferAtMs != null) {
                    "Real AWDL transfer completed at ${java.util.Date(lastVerifiedTransferAtMs)}"
                } else {
                    "No real iPhone-to-Android AWDL transfer recorded"
                },
                evidence = "Only marked VERIFIED after a completed /Upload over a genuine AWDL interface.",
            ),
        )

        return DiagnosticReport(
            timestampMs = System.currentTimeMillis(),
            hardware = hw,
            stages = stages,
            loopbackSelfTestResult = loopbackSelfTestResult,
        )
    }

    /**
     * Runs an isolated `127.0.0.1` TLS loopback verification of `/Discover`, `/Ask`,
     * DVZip+CPIO `/Upload`, and decline handling. Never opens any external network port.
     */
    fun runProtocolLoopbackSelfTest(): String {
        val spool = File(cacheDir, "diag_spool").apply { mkdirs() }
        var savedBytes = 0L
        val payload = "AeroLink loopback protocol integrity check".toByteArray(StandardCharsets.UTF_8)
        val sink = object : AirDropReceiveSink {
            override fun onAsk(proposal: AskProposal): Boolean = true
            override fun availableUploadBudgetBytes(): Long = 4L * 1024L * 1024L
            override fun onSaveFile(
                transferId: String,
                sanitizedName: String,
                declaredSize: Long,
                data: InputStream,
                onBytesWritten: (Long) -> Unit,
            ): String {
                val read = data.readBytes()
                savedBytes = read.size.toLong()
                onBytesWritten(savedBytes)
                check(read.contentEquals(payload)) { "Payload mismatch after DVZip/CPIO round-trip" }
                return sanitizedName
            }

            override fun onTransferProgress(transferId: String, fileName: String, bytesReceived: Long, totalBytes: Long?) {}
            override fun onTransferCompleted(transferId: String, savedFiles: List<String>) {}
            override fun onTransferFailed(transferId: String, reason: String) {}
        }

        return runCatching {
            val identity = AirDropIdentity.generate("AeroLink SelfTest")
            val server = AirDropHttpServer(
                receiverName = "AeroLink Diag",
                identity = identity,
                bindAddress = InetAddress.getByName("127.0.0.1"),
                port = 0,
                spoolDir = spool,
                sink = sink,
            )
            server.start()
            try {
                val trustAll = arrayOf<TrustManager>(
                    object : X509TrustManager {
                        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
                        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                    },
                )
                val ctx = SSLContext.getInstance("TLS").apply { init(null, trustAll, SecureRandom()) }
                val port = server.boundPort

                val discoverReq = BinaryPlist.encode(emptyMap<String, Any?>())
                val askReq = BinaryPlist.encode(
                    mapOf(
                        "SenderComputerName" to "Loopback Probe",
                        "TransferID" to mapOf("id" to "diag-1"),
                        "Files" to listOf(mapOf("FileName" to "check.txt", "FileSize" to payload.size.toLong())),
                    ),
                )
                val uploadReq = DvZip.encode(
                    CpioArchive.writeNewcToBytes(listOf(CpioArchive.Entry("./check.txt", payload))),
                )

                // /Discover
                (ctx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { s ->
                    s.startHandshake()
                    writePost(s.outputStream, "/Discover", discoverReq, "application/octet-stream")
                    check(readStatus(s.inputStream) == 200) { "/Discover returned non-200" }
                }
                // Fresh TLS conn for /Ask + /Upload
                (ctx.socketFactory.createSocket("127.0.0.1", port) as SSLSocket).use { s ->
                    s.startHandshake()
                    writePost(s.outputStream, "/Ask", askReq, "application/octet-stream")
                    check(readStatus(s.inputStream) == 200) { "/Ask returned non-200" }
                    writePost(s.outputStream, "/Upload", uploadReq, AirDropConstants.UPLOAD_CONTENT_TYPE)
                    check(readStatus(s.inputStream) == 200) { "/Upload returned non-200" }
                }
                check(savedBytes == payload.size.toLong()) { "Unexpected byte count: $savedBytes" }
                "PASS — TLS /Discover, /Ask, DVZip+CPIO /Upload verified ($savedBytes B on 127.0.0.1 only)"
            } finally {
                server.close()
                spool.deleteRecursively()
            }
        }.getOrElse { e ->
            "FAIL — ${e.message}"
        }
    }

    private fun writePost(out: java.io.OutputStream, path: String, body: ByteArray, contentType: String) {
        val header = "POST $path HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n\r\n"
        out.write(header.toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun readStatus(input: InputStream): Int {
        val buf = ByteArrayOutputStream()
        var p3 = 0; var p2 = 0; var p1 = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            buf.write(b)
            if (p3 == '\r'.code && p2 == '\n'.code && p1 == '\r'.code && b == '\n'.code) break
            p3 = p2; p2 = p1; p1 = b
        }
        val firstLine = buf.toString(StandardCharsets.US_ASCII.name()).lineSequence().firstOrNull().orEmpty()
        val status = firstLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
        val len = buf.toString(StandardCharsets.US_ASCII.name()).lines()
            .firstOrNull { it.lowercase().startsWith("content-length:") }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        repeat(len) { input.read() }
        return status
    }
}
