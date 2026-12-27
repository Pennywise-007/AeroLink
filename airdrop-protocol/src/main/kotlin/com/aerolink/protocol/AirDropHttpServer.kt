package com.aerolink.protocol

import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket

enum class ReceiverVisibility {
    EVERYONE,
    CONTACTS_ONLY,
}

data class AskFileMeta(
    val name: String,
    val uti: String,
    val sizeBytes: Long,
)

data class AskProposal(
    val senderName: String,
    val senderModel: String,
    val transferId: String,
    val files: List<AskFileMeta>,
    val itemsCount: Int,
    val hasValidationRecord: Boolean,
)

interface AirDropReceiveSink {
    /**
     * Suspends/blocks until user accepts or declines the incoming transfer proposal.
     * Return true to accept, false to decline (server replies 403).
     */
    fun onAsk(proposal: AskProposal): Boolean

    /** Returns the maximum number of bytes acceptable for the next upload body. */
    fun availableUploadBudgetBytes(): Long

    /**
     * Persists a single validated file extracted from the upload archive.
     * Return the final saved filename (after duplicate disambiguation).
     */
    fun onSaveFile(
        transferId: String,
        sanitizedName: String,
        declaredSize: Long,
        data: InputStream,
        onBytesWritten: (Long) -> Unit,
    ): String

    fun onTransferProgress(transferId: String, fileName: String, bytesReceived: Long, totalBytes: Long?)
    fun onTransferCompleted(transferId: String, savedFiles: List<String>)
    fun onTransferFailed(transferId: String, reason: String)
}

/**
 * AirDrop HTTPS/TLS receiver handling `/Discover`, `/Ask`, and `/Upload`.
 * Transport-agnostic: callers explicitly pass the bind address (must be a verified
 * `awdl0` link-local IPv6 address in production, or `127.0.0.1` for diagnostic self-tests).
 */
class AirDropHttpServer(
    val receiverName: String,
    val modelName: String = AirDropConstants.DEFAULT_MODEL_NAME,
    val visibility: ReceiverVisibility = ReceiverVisibility.EVERYONE,
    val identity: AirDropIdentity,
    private val bindAddress: InetAddress,
    private val port: Int = AirDropConstants.AIRDROP_PORT,
    private val spoolDir: File,
    private val sink: AirDropReceiveSink,
) : Closeable {

    private val running = AtomicBoolean(false)
    private val uploadsInFlight = AtomicInteger(0)
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "AeroLink-HTTPS").apply { isDaemon = true }
    }
    private var serverSocket: SSLServerSocket? = null
    private var acceptThread: Thread? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: port

    val isRunning: Boolean
        get() = running.get()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        if (!spoolDir.exists()) spoolDir.mkdirs()

        val factory = identity.sslContext.serverSocketFactory
        val socket = (factory.createServerSocket(port, 16, bindAddress) as SSLServerSocket).apply {
            reuseAddress = true
            needClientAuth = false
            wantClientAuth = false
        }
        serverSocket = socket

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept() as SSLSocket
                    client.soTimeout = AirDropConstants.SOCKET_IDLE_TIMEOUT_MS
                    executor.execute { handleConnection(client) }
                } catch (_: SocketException) {
                    if (running.get()) break
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "AeroLink-Accept").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        executor.shutdownNow()
    }

    private fun handleConnection(socket: SSLSocket) {
        var acceptedAsk: AskProposal? = null
        try {
            socket.use { s ->
                s.startHandshake()
                val input = s.inputStream
                val output = s.outputStream

                while (running.get() && !s.isClosed) {
                    val head = try {
                        AirDropHttp.readHead(input)
                    } catch (_: SocketTimeoutException) {
                        return
                    } ?: return

                    if (head.method == "GET" && head.path == "/health") {
                        AirDropHttp.writeResponse(
                            output,
                            200,
                            "OK",
                            "{\"status\":\"ok\"}".toByteArray(StandardCharsets.UTF_8),
                            "application/json",
                            closeConnection = head.wantsClose,
                        )
                        if (head.wantsClose) return
                        continue
                    }

                    if (head.method != "POST") {
                        AirDropHttp.writeResponse(output, 501, "Not Implemented", closeConnection = true)
                        return
                    }

                    val shouldClose = when (head.path) {
                        "/Discover" -> handleDiscover(input, output, head)
                        "/Ask" -> {
                            val result = handleAsk(input, output, head)
                            if (result.first != null) acceptedAsk = result.first
                            result.second
                        }
                        "/Upload" -> handleUpload(input, output, head, acceptedAsk)
                        else -> {
                            AirDropHttp.writeResponse(output, 404, "Not Found", closeConnection = true)
                            true
                        }
                    }
                    if (shouldClose || head.wantsClose) return
                }
            }
        } catch (_: Throwable) {
            // Peer disconnected or TLS failed cleanly.
        }
    }

    private fun handleDiscover(
        input: InputStream,
        output: java.io.OutputStream,
        head: AirDropHttp.RequestHead,
    ): Boolean {
        return try {
            if (head.expectContinue) AirDropHttp.writeContinue(output)
            AirDropHttp.readBodyToBytes(input, head, AirDropConstants.MAX_METADATA_BYTES)
            val responseDict = linkedMapOf<String, Any?>(
                "ReceiverMediaCapabilities" to AirDropConstants.MEDIA_CAPABILITIES_JSON.toByteArray(StandardCharsets.UTF_8),
                "ReceiverComputerName" to receiverName,
                "ReceiverModelName" to modelName,
            )
            val body = BinaryPlist.encode(responseDict)
            AirDropHttp.writeResponse(output, 200, "OK", body, "application/octet-stream")
            false
        } catch (e: AirDropProtocolException) {
            AirDropHttp.writeResponse(output, 400, "Bad Request", closeConnection = true)
            true
        }
    }

    private fun handleAsk(
        input: InputStream,
        output: java.io.OutputStream,
        head: AirDropHttp.RequestHead,
    ): Pair<AskProposal?, Boolean> {
        return try {
            if (head.expectContinue) AirDropHttp.writeContinue(output)
            val raw = AirDropHttp.readBodyToBytes(input, head, AirDropConstants.MAX_METADATA_BYTES)
            @Suppress("UNCHECKED_CAST")
            val dict = (if (raw.isNotEmpty()) BinaryPlist.decode(raw) else emptyMap<String, Any?>()) as? Map<String, Any?>
                ?: emptyMap()

            val senderName = (dict["SenderComputerName"] as? String).orEmpty().ifBlank { "Unknown Apple Device" }
            val senderModel = (dict["SenderModelName"] as? String).orEmpty()
            val transferIdMap = dict["TransferID"] as? Map<*, *>
            val transferId = (transferIdMap?.get("id") as? String)
                ?: "tx-${System.currentTimeMillis()}"
            val hasRecord = dict["SenderRecordData"] is ByteArray

            val rawFiles = dict["Files"] as? List<*> ?: emptyList<Any?>()
            val files = rawFiles.mapNotNull { entry ->
                val f = entry as? Map<*, *> ?: return@mapNotNull null
                val name = f["FileName"] as? String ?: return@mapNotNull null
                val uti = f["FileType"] as? String ?: "public.data"
                val size = (f["FileSize"] as? Number)?.toLong()?.coerceAtLeast(0L) ?: 0L
                AskFileMeta(name, uti, size)
            }
            val itemsCount = (dict["Items"] as? List<*>)?.size ?: files.size

            if (itemsCount > AirDropConstants.MAX_ARCHIVE_MEMBERS) {
                AirDropHttp.writeResponse(output, 413, "Payload Too Large", closeConnection = true)
                return Pair(null, true)
            }

            // Contacts-only gate: require sender validation record (full Apple CA chain check
            // requires bundled Apple Root CA validation; never bypass silently).
            if (visibility == ReceiverVisibility.CONTACTS_ONLY && !hasRecord) {
                AirDropHttp.writeResponse(output, 403, "Forbidden", closeConnection = true)
                return Pair(null, true)
            }

            val proposal = AskProposal(
                senderName = senderName,
                senderModel = senderModel,
                transferId = transferId,
                files = files,
                itemsCount = itemsCount,
                hasValidationRecord = hasRecord,
            )

            val accepted = sink.onAsk(proposal)
            if (!accepted) {
                AirDropHttp.writeResponse(output, 403, "Declined", closeConnection = true)
                return Pair(null, true)
            }

            val responseDict = linkedMapOf<String, Any?>(
                "ReceiverMediaCapabilities" to AirDropConstants.MEDIA_CAPABILITIES_JSON.toByteArray(StandardCharsets.UTF_8),
                "ReceiverComputerName" to receiverName,
                "ReceiverModelName" to modelName,
            )
            AirDropHttp.writeResponse(
                output,
                200,
                "OK",
                BinaryPlist.encode(responseDict),
                "application/octet-stream",
            )
            Pair(proposal, false)
        } catch (e: AirDropProtocolException) {
            AirDropHttp.writeResponse(output, 400, "Bad Request", closeConnection = true)
            Pair(null, true)
        }
    }

    private fun handleUpload(
        input: InputStream,
        output: java.io.OutputStream,
        head: AirDropHttp.RequestHead,
        acceptedAsk: AskProposal?,
    ): Boolean {
        if (acceptedAsk == null) {
            AirDropHttp.writeResponse(output, 403, "No Accepted Ask", closeConnection = true)
            return true
        }
        val slot = uploadsInFlight.incrementAndGet()
        if (slot > AirDropConstants.MAX_CONCURRENT_UPLOADS) {
            uploadsInFlight.decrementAndGet()
            AirDropHttp.writeResponse(output, 503, "Busy", closeConnection = true)
            return true
        }

        val budget = sink.availableUploadBudgetBytes().coerceAtLeast(1024L)
        val wireTemp = File(spoolDir, "upload_${System.nanoTime()}.dvz")
        val cpioTemp = File(spoolDir, "upload_${System.nanoTime()}.cpio")
        val savedNames = ArrayList<String>()

        return try {
            if (head.expectContinue) AirDropHttp.writeContinue(output)

            val totalExpected = head.contentLength
                ?: acceptedAsk.files.sumOf { it.sizeBytes }.takeIf { it > 0L }

            FileOutputStream(wireTemp).use { fos ->
                AirDropHttp.readBodyToStream(input, head, fos, budget) { rx, tot ->
                    sink.onTransferProgress(
                        acceptedAsk.transferId,
                        acceptedAsk.files.firstOrNull()?.name ?: "Incoming transfer",
                        rx,
                        tot ?: totalExpected,
                    )
                }
            }

            FileInputStream(wireTemp).use { wis ->
                FileOutputStream(cpioTemp).use { cos ->
                    DvZip.decodeStream(wis, cos, budget)
                }
            }

            FileInputStream(cpioTemp).use { cis ->
                CpioArchive.extract(
                    input = cis,
                    maxMembers = AirDropConstants.MAX_ARCHIVE_MEMBERS,
                    maxTotalBytes = budget,
                ) { sanitizedName, declaredSize, stream ->
                    val saved = sink.onSaveFile(
                        transferId = acceptedAsk.transferId,
                        sanitizedName = sanitizedName,
                        declaredSize = declaredSize,
                        data = stream,
                    ) { written ->
                        sink.onTransferProgress(
                            acceptedAsk.transferId,
                            sanitizedName,
                            written,
                            declaredSize.takeIf { it > 0L },
                        )
                    }
                    savedNames.add(saved)
                }
            }

            if (savedNames.isEmpty()) {
                sink.onTransferFailed(acceptedAsk.transferId, "Archive contained no valid files")
                AirDropHttp.writeResponse(output, 400, "Empty Archive", closeConnection = true)
                true
            } else {
                sink.onTransferCompleted(acceptedAsk.transferId, savedNames)
                AirDropHttp.writeResponse(output, 200, "OK", ByteArray(0))
                false
            }
        } catch (e: Throwable) {
            sink.onTransferFailed(acceptedAsk.transferId, e.message ?: "Upload failed")
            AirDropHttp.writeResponse(output, 500, "Upload Failed", closeConnection = true)
            true
        } finally {
            uploadsInFlight.decrementAndGet()
            runCatching { wireTemp.delete() }
            runCatching { cpioTemp.delete() }
        }
    }
}
