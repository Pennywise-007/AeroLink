package com.aerolink.transport

import android.content.Context
import com.aerolink.awdl.AwdlActiveSession
import com.aerolink.files.AeroLinkStorage
import com.aerolink.files.TransferHistoryStore
import com.aerolink.files.TransferRecord
import com.aerolink.files.TransferStatus
import com.aerolink.protocol.AirDropConstants
import com.aerolink.protocol.AirDropHttpServer
import com.aerolink.protocol.AirDropIdentity
import com.aerolink.protocol.AirDropReceiveSink
import com.aerolink.protocol.AskProposal
import com.aerolink.protocol.ReceiverVisibility
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class IncomingConsentRequest(
    val proposal: AskProposal,
    val totalDeclaredBytes: Long,
    val createdAtMs: Long = System.currentTimeMillis(),
)

data class TransferProgressState(
    val transferId: String,
    val senderName: String,
    val fileName: String,
    val bytesReceived: Long,
    val totalBytes: Long?,
    val isActive: Boolean,
)

/**
 * Coordinates the AirDrop HTTPS/TLS receiver bound strictly to a verified AWDL session.
 * Handles explicit user consent (with bounded timeout), transfer cancellation, streaming
 * persistence into `Downloads/AeroLink`, and history recording.
 */
class AirDropTransportEngine(
    private val context: Context,
    private val storage: AeroLinkStorage,
    private val historyStore: TransferHistoryStore,
) {
    private val _pendingConsent = MutableStateFlow<IncomingConsentRequest?>(null)
    val pendingConsent: StateFlow<IncomingConsentRequest?> = _pendingConsent.asStateFlow()

    private val _activeProgress = MutableStateFlow<TransferProgressState?>(null)
    val activeProgress: StateFlow<TransferProgressState?> = _activeProgress.asStateFlow()

    private val _serverListening = MutableStateFlow(false)
    val serverListening: StateFlow<Boolean> = _serverListening.asStateFlow()

    private val _lastVerifiedTransferAtMs = MutableStateFlow<Long?>(null)
    val lastVerifiedTransferAtMs: StateFlow<Long?> = _lastVerifiedTransferAtMs.asStateFlow()

    private val consentDecisions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    private val cancelFlag = AtomicBoolean(false)
    private val senderByTransfer = ConcurrentHashMap<String, String>()
    private val bytesByTransfer = ConcurrentHashMap<String, Long>()

    @Volatile
    private var server: AirDropHttpServer? = null

    @Volatile
    var currentBoundPort: Int? = null
        private set

    fun startOnAwdl(
        session: AwdlActiveSession,
        receiverName: String,
        visibility: ReceiverVisibility,
        maxTransferBytes: Long = AirDropConstants.DEFAULT_MAX_TRANSFER_BYTES,
    ) {
        stop()
        val identity = AirDropIdentity.generate(receiverName)
        val spoolDir = File(context.cacheDir, "airdrop_spool").apply { mkdirs() }
        val httpServer = AirDropHttpServer(
            receiverName = receiverName,
            visibility = visibility,
            identity = identity,
            bindAddress = session.linkLocalAddress,
            port = AirDropConstants.AIRDROP_PORT,
            spoolDir = spoolDir,
            sink = createSink(maxTransferBytes),
        )
        httpServer.start()
        server = httpServer
        currentBoundPort = httpServer.boundPort
        _serverListening.value = true
    }

    fun stop() {
        cancelActiveTransfer()
        consentDecisions.values.forEach { it.complete(false) }
        consentDecisions.clear()
        _pendingConsent.value = null
        _activeProgress.value = null
        runCatching { server?.close() }
        server = null
        currentBoundPort = null
        _serverListening.value = false
    }

    fun respondToConsent(transferId: String, accept: Boolean) {
        consentDecisions.remove(transferId)?.complete(accept)
        if (_pendingConsent.value?.proposal?.transferId == transferId) {
            _pendingConsent.value = null
        }
    }

    fun cancelActiveTransfer() {
        cancelFlag.set(true)
    }

    private fun createSink(maxTransferBytes: Long): AirDropReceiveSink = object : AirDropReceiveSink {
        override fun onAsk(proposal: AskProposal): Boolean {
            cancelFlag.set(false)
            val totalDeclared = proposal.files.sumOf { it.sizeBytes }
            senderByTransfer[proposal.transferId] = proposal.senderName

            val deferred = CompletableDeferred<Boolean>()
            consentDecisions[proposal.transferId] = deferred
            _pendingConsent.value = IncomingConsentRequest(proposal, totalDeclared)

            val accepted = runBlocking {
                withTimeoutOrNull(AirDropConstants.CONSENT_TIMEOUT_MS) {
                    deferred.await()
                } ?: false
            }
            consentDecisions.remove(proposal.transferId)
            if (_pendingConsent.value?.proposal?.transferId == proposal.transferId) {
                _pendingConsent.value = null
            }

            if (!accepted) {
                historyStore.add(
                    TransferRecord(
                        id = proposal.transferId,
                        senderName = proposal.senderName,
                        fileNames = proposal.files.map { it.name },
                        totalBytes = totalDeclared,
                        status = TransferStatus.DECLINED,
                        timestampMs = System.currentTimeMillis(),
                    ),
                )
            }
            return accepted
        }

        override fun availableUploadBudgetBytes(): Long =
            storage.computeReceiveBudgetBytes(maxTransferBytes)

        override fun onSaveFile(
            transferId: String,
            sanitizedName: String,
            declaredSize: Long,
            data: InputStream,
            onBytesWritten: (Long) -> Unit,
        ): String {
            if (cancelFlag.get()) {
                throw IllegalStateException("Transfer cancelled by user")
            }
            val wrapped = object : InputStream() {
                override fun read(): Int {
                    if (cancelFlag.get()) throw IllegalStateException("Transfer cancelled by user")
                    return data.read()
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (cancelFlag.get()) throw IllegalStateException("Transfer cancelled by user")
                    return data.read(b, off, len)
                }
            }
            val result = storage.saveStream(
                sanitizedName = sanitizedName,
                mimeType = AeroLinkStorage.mimeTypeForFile(sanitizedName),
                data = wrapped,
                maxBytes = maxTransferBytes,
                onBytesWritten = onBytesWritten,
            )
            bytesByTransfer[transferId] = (bytesByTransfer[transferId] ?: 0L) + result.bytesWritten
            return result.displayName
        }

        override fun onTransferProgress(
            transferId: String,
            fileName: String,
            bytesReceived: Long,
            totalBytes: Long?,
        ) {
            _activeProgress.value = TransferProgressState(
                transferId = transferId,
                senderName = senderByTransfer[transferId] ?: "Apple Device",
                fileName = fileName,
                bytesReceived = bytesReceived,
                totalBytes = totalBytes,
                isActive = true,
            )
        }

        override fun onTransferCompleted(transferId: String, savedFiles: List<String>) {
            val sender = senderByTransfer.remove(transferId) ?: "Apple Device"
            val bytes = bytesByTransfer.remove(transferId) ?: 0L
            _activeProgress.value = null
            _lastVerifiedTransferAtMs.value = System.currentTimeMillis()
            historyStore.add(
                TransferRecord(
                    id = transferId,
                    senderName = sender,
                    fileNames = savedFiles,
                    totalBytes = bytes,
                    status = TransferStatus.COMPLETED,
                    timestampMs = System.currentTimeMillis(),
                ),
            )
        }

        override fun onTransferFailed(transferId: String, reason: String) {
            val sender = senderByTransfer.remove(transferId) ?: "Apple Device"
            val bytes = bytesByTransfer.remove(transferId) ?: 0L
            val cancelled = cancelFlag.getAndSet(false)
            _activeProgress.value = null
            historyStore.add(
                TransferRecord(
                    id = transferId,
                    senderName = sender,
                    fileNames = emptyList(),
                    totalBytes = bytes,
                    status = if (cancelled) TransferStatus.CANCELLED else TransferStatus.FAILED,
                    timestampMs = System.currentTimeMillis(),
                    errorMessage = reason,
                ),
            )
        }
    }
}
