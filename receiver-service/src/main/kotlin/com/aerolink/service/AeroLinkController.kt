package com.aerolink.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.aerolink.awdl.AwdlAvailability
import com.aerolink.awdl.AwdlBackend
import com.aerolink.awdl.AwdlStartResult
import com.aerolink.awdl.SystemAwdlInterfaceBackend
import com.aerolink.diagnostics.DiagnosticReport
import com.aerolink.diagnostics.DiagnosticRunner
import com.aerolink.discovery.AirDropMdnsResponder
import com.aerolink.discovery.BleAdvertStatus
import com.aerolink.discovery.BleContinuityAdvertiser
import com.aerolink.discovery.MdnsStatus
import com.aerolink.files.AeroLinkStorage
import com.aerolink.files.TransferHistoryStore
import com.aerolink.files.TransferRecord
import com.aerolink.transport.AirDropTransportEngine
import com.aerolink.transport.IncomingConsentRequest
import com.aerolink.transport.TransferProgressState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ReceiverState(val label: String) {
    OFFLINE("Offline"),
    INITIALISING("Initialising"),
    DISCOVERABLE("Discoverable"),
    RECEIVING("Receiving"),
    ERROR("Error"),
}

data class ReceiverSnapshot(
    val state: ReceiverState = ReceiverState.OFFLINE,
    val connectionSummary: String = "Idle",
    val statusDetail: String = "Tap Start Receiving to begin.",
    val awdlAvailability: AwdlAvailability = AwdlAvailability.BLOCKED_UNROOTED_STOCK,
    val awdlSummary: String = "Checking...",
    val awdlBackendName: String = "System AWDL Interface Probe",
    val isNativeAwdlActive: Boolean = false,
)

/**
 * Single process-wide coordinator wiring the replaceable [AwdlBackend],
 * discovery engines, HTTPS/TLS transport, storage, diagnostics, and UI.
 */
class AeroLinkController private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsStore = AeroLinkSettingsStore(appContext)
    val storage = AeroLinkStorage(appContext)
    val historyStore = TransferHistoryStore(appContext)
    val awdlBackend: AwdlBackend = SystemAwdlInterfaceBackend(appContext)
    val bleAdvertiser = BleContinuityAdvertiser(appContext)
    val mdnsResponder = AirDropMdnsResponder(appContext)
    val transportEngine = AirDropTransportEngine(appContext, storage, historyStore)
    val diagnosticRunner = DiagnosticRunner(awdlBackend, appContext.cacheDir)

    private val _snapshot = MutableStateFlow(ReceiverSnapshot())
    val snapshot: StateFlow<ReceiverSnapshot> = _snapshot.asStateFlow()

    private val _diagnosticReport = MutableStateFlow<DiagnosticReport?>(null)
    val diagnosticReport: StateFlow<DiagnosticReport?> = _diagnosticReport.asStateFlow()

    private val _loopbackSelfTestResult = MutableStateFlow<String?>(null)
    val loopbackSelfTestResult: StateFlow<String?> = _loopbackSelfTestResult.asStateFlow()

    val bleStatus: StateFlow<BleAdvertStatus> = bleAdvertiser.status
    val mdnsStatus: StateFlow<MdnsStatus> = mdnsResponder.status
    val pendingConsent: StateFlow<IncomingConsentRequest?> = transportEngine.pendingConsent
    val activeProgress: StateFlow<TransferProgressState?> = transportEngine.activeProgress
    val recentTransfers: StateFlow<List<TransferRecord>> = historyStore.records

    init {
        refreshDiagnostics()
        scope.launch {
            transportEngine.activeProgress.collect { progress ->
                if (progress?.isActive == true) {
                    _snapshot.value = _snapshot.value.copy(
                        state = ReceiverState.RECEIVING,
                        connectionSummary = "Receiving from ${progress.senderName}",
                        statusDetail = progress.fileName,
                    )
                } else if (_snapshot.value.state == ReceiverState.RECEIVING) {
                    val active = _snapshot.value.isNativeAwdlActive
                    _snapshot.value = _snapshot.value.copy(
                        state = if (active) ReceiverState.DISCOVERABLE else ReceiverState.ERROR,
                        connectionSummary = if (active) "AWDL ready" else "AWDL unavailable",
                        statusDetail = if (active) "Ready for incoming AirDrop transfers." else _snapshot.value.statusDetail,
                    )
                }
            }
        }
    }

    fun requestStartService() {
        val intent = Intent(appContext, AeroLinkService::class.java).apply {
            action = AeroLinkService.ACTION_START
        }
        ContextCompat.startForegroundService(appContext, intent)
    }

    fun requestStopService() {
        val intent = Intent(appContext, AeroLinkService::class.java).apply {
            action = AeroLinkService.ACTION_STOP
        }
        appContext.startService(intent)
    }

    internal fun startReceiverPipeline() {
        val settings = settingsStore.settings.value
        _snapshot.value = _snapshot.value.copy(
            state = ReceiverState.INITIALISING,
            connectionSummary = "Probing wireless stack",
            statusDetail = "Checking AWDL interface and starting BLE wake...",
            awdlBackendName = awdlBackend.displayName,
        )

        val bleStarted = bleAdvertiser.start(arm = settings.bleAdvertArm, lowPower = false)
        when (val awdlResult = awdlBackend.start()) {
            is AwdlStartResult.Ready -> {
                val session = awdlResult.session
                runCatching {
                    transportEngine.startOnAwdl(
                        session = session,
                        receiverName = settings.deviceName,
                        visibility = settings.visibility,
                        maxTransferBytes = settings.maxTransferBytes,
                    )
                    val mdnsOk = mdnsResponder.start(
                        session = session,
                        port = transportEngine.currentBoundPort ?: 8771,
                        hostnameLabel = settings.deviceName,
                    )
                    _snapshot.value = ReceiverSnapshot(
                        state = ReceiverState.DISCOVERABLE,
                        connectionSummary = "${session.interfaceName} active",
                        statusDetail = if (mdnsOk && bleStarted) {
                            "Discoverable on native AWDL + BLE wake."
                        } else if (mdnsOk) {
                            "AWDL + mDNS active (grant BLE permission for iPhone wake)."
                        } else {
                            "AWDL active, mDNS announcement failed — check Diagnostics."
                        },
                        awdlAvailability = AwdlAvailability.OPERATIONAL,
                        awdlSummary = "Operational (${session.interfaceName})",
                        awdlBackendName = awdlBackend.displayName,
                        isNativeAwdlActive = true,
                    )
                }.onFailure { e ->
                    mdnsResponder.stop()
                    transportEngine.stop()
                    _snapshot.value = ReceiverSnapshot(
                        state = ReceiverState.ERROR,
                        connectionSummary = "Service bind failed",
                        statusDetail = e.message ?: "Unable to bind AirDrop HTTPS server",
                        awdlAvailability = AwdlAvailability.INTERFACE_DEGRADED,
                        awdlSummary = "Bind error on ${session.interfaceName}",
                        awdlBackendName = awdlBackend.displayName,
                        isNativeAwdlActive = false,
                    )
                }
            }
            is AwdlStartResult.Unavailable -> {
                mdnsResponder.stop()
                transportEngine.stop()
                val bleClause = if (bleStarted) {
                    "BLE Continuity wake (0x004C/0x05) is active, but "
                } else {
                    "BLE wake did not start, and "
                }
                _snapshot.value = ReceiverSnapshot(
                    state = ReceiverState.ERROR,
                    connectionSummary = "AWDL blocked (unrooted OS)",
                    statusDetail = "${bleClause}native AirDrop cannot appear on iPhone until an AWDL interface (awdl0/mosey0) is provided by the OS or driver.",
                    awdlAvailability = awdlResult.availability,
                    awdlSummary = when (awdlResult.availability) {
                        AwdlAvailability.INTERFACE_DEGRADED -> "Degraded interface"
                        AwdlAvailability.BLOCKED_UNROOTED_STOCK -> "Unavailable (stock unrooted)"
                        AwdlAvailability.OPERATIONAL -> "Operational"
                    },
                    awdlBackendName = awdlBackend.displayName,
                    isNativeAwdlActive = false,
                )
            }
        }
        refreshDiagnostics()
    }

    internal fun stopReceiverPipeline() {
        mdnsResponder.stop()
        transportEngine.stop()
        bleAdvertiser.stop()
        awdlBackend.stop()
        val hw = awdlBackend.probe()
        _snapshot.value = ReceiverSnapshot(
            state = ReceiverState.OFFLINE,
            connectionSummary = "Idle",
            statusDetail = "Receiver stopped.",
            awdlAvailability = hw.availability,
            awdlSummary = when (hw.availability) {
                AwdlAvailability.OPERATIONAL -> "Operational (${hw.awdlInterface?.name})"
                AwdlAvailability.INTERFACE_DEGRADED -> "Degraded (${hw.awdlInterface?.name})"
                AwdlAvailability.BLOCKED_UNROOTED_STOCK -> "Unavailable (stock unrooted)"
            },
            awdlBackendName = awdlBackend.displayName,
            isNativeAwdlActive = false,
        )
        refreshDiagnostics()
    }

    fun refreshDiagnostics() {
        scope.launch {
            val report = diagnosticRunner.run(
                bleStatus = bleStatus.value,
                mdnsStatus = mdnsStatus.value,
                serverListening = transportEngine.serverListening.value,
                boundPort = transportEngine.currentBoundPort,
                lastVerifiedTransferAtMs = transportEngine.lastVerifiedTransferAtMs.value,
                loopbackSelfTestResult = _loopbackSelfTestResult.value,
            )
            _diagnosticReport.value = report
            if (_snapshot.value.state == ReceiverState.OFFLINE) {
                _snapshot.value = _snapshot.value.copy(
                    awdlAvailability = report.hardware.availability,
                    awdlSummary = when (report.hardware.availability) {
                        AwdlAvailability.OPERATIONAL -> "Operational (${report.hardware.awdlInterface?.name})"
                        AwdlAvailability.INTERFACE_DEGRADED -> "Degraded (${report.hardware.awdlInterface?.name})"
                        AwdlAvailability.BLOCKED_UNROOTED_STOCK -> "Unavailable (stock unrooted)"
                    },
                )
            }
        }
    }

    fun runLoopbackSelfTest() {
        scope.launch {
            _loopbackSelfTestResult.value = "Running..."
            val result = diagnosticRunner.runProtocolLoopbackSelfTest()
            _loopbackSelfTestResult.value = result
            refreshDiagnostics()
        }
    }

    fun respondToConsent(transferId: String, accept: Boolean) {
        transportEngine.respondToConsent(transferId, accept)
    }

    fun cancelActiveTransfer() {
        transportEngine.cancelActiveTransfer()
    }

    companion object {
        @Volatile
        private var instance: AeroLinkController? = null

        fun get(context: Context): AeroLinkController =
            instance ?: synchronized(this) {
                instance ?: AeroLinkController(context.applicationContext).also { instance = it }
            }
    }
}
