package com.aerolink.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aerolink.awdl.AwdlAvailability
import com.aerolink.discovery.BleAdvertArm
import com.aerolink.files.AeroLinkStorage
import com.aerolink.files.TransferRecord
import com.aerolink.files.TransferStatus
import com.aerolink.protocol.ReceiverVisibility
import com.aerolink.service.AeroLinkController
import com.aerolink.service.ReceiverState
import com.aerolink.ui.theme.AeroColors
import com.aerolink.ui.theme.AeroLinkTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun AeroLinkApp(
    controller: AeroLinkController,
    onRequestPermissionsAndStart: () -> Unit,
) {
    AeroLinkTheme {
        var showDiagnostics by remember { mutableStateOf(false) }
        var showNameDialog by remember { mutableStateOf(false) }
        var showVisibilityDialog by remember { mutableStateOf(false) }

        val snapshot by controller.snapshot.collectAsStateWithLifecycle()
        val settings by controller.settingsStore.settings.collectAsStateWithLifecycle()
        val bleStatus by controller.bleStatus.collectAsStateWithLifecycle()
        val recentTransfers by controller.recentTransfers.collectAsStateWithLifecycle()
        val activeProgress by controller.activeProgress.collectAsStateWithLifecycle()
        val pendingConsent by controller.pendingConsent.collectAsStateWithLifecycle()
        val diagnosticReport by controller.diagnosticReport.collectAsStateWithLifecycle()
        val loopbackResult by controller.loopbackSelfTestResult.collectAsStateWithLifecycle()

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(AeroColors.Black)
                .safeDrawingPadding(),
        ) {
            if (showDiagnostics) {
                DiagnosticsScreen(
                    report = diagnosticReport,
                    loopbackResult = loopbackResult,
                    onBack = { showDiagnostics = false },
                    onRefresh = { controller.refreshDiagnostics() },
                    onRunLoopbackTest = { controller.runLoopbackSelfTest() },
                )
            } else {
                MainReceiverScreen(
                    state = snapshot.state,
                    connectionSummary = snapshot.connectionSummary,
                    statusDetail = snapshot.statusDetail,
                    awdlAvailability = snapshot.awdlAvailability,
                    awdlSummary = snapshot.awdlSummary,
                    backendName = snapshot.awdlBackendName,
                    bleDetail = if (bleStatus.isAdvertising) "Advertising (0x004C / 0x05)" else bleStatus.detail,
                    bleActive = bleStatus.isAdvertising,
                    deviceName = settings.deviceName,
                    visibility = settings.visibility,
                    bleArm = settings.bleAdvertArm,
                    saveLocation = controller.storage.displayLocation,
                    activeProgress = activeProgress?.let {
                        ActiveProgressUi(it.fileName, it.senderName, it.bytesReceived, it.totalBytes)
                    },
                    recentTransfers = recentTransfers,
                    onStart = onRequestPermissionsAndStart,
                    onStop = { controller.requestStopService() },
                    onCancelTransfer = { controller.cancelActiveTransfer() },
                    onEditName = { showNameDialog = true },
                    onEditVisibility = { showVisibilityDialog = true },
                    onOpenDiagnostics = {
                        controller.refreshDiagnostics()
                        showDiagnostics = true
                    },
                )
            }

            pendingConsent?.let { request ->
                IncomingConsentDialog(
                    request = request,
                    onAccept = { controller.respondToConsent(request.proposal.transferId, accept = true) },
                    onDecline = { controller.respondToConsent(request.proposal.transferId, accept = false) },
                )
            }

            if (showNameDialog) {
                EditDeviceNameDialog(
                    currentName = settings.deviceName,
                    onDismiss = { showNameDialog = false },
                    onSave = {
                        controller.settingsStore.updateDeviceName(it)
                        showNameDialog = false
                    },
                )
            }

            if (showVisibilityDialog) {
                VisibilityPickerDialog(
                    currentVisibility = settings.visibility,
                    currentBleArm = settings.bleAdvertArm,
                    onDismiss = { showVisibilityDialog = false },
                    onSelectVisibility = { controller.settingsStore.updateVisibility(it) },
                    onSelectBleArm = { controller.settingsStore.updateBleArm(it) },
                )
            }
        }
    }
}

private data class ActiveProgressUi(
    val fileName: String,
    val senderName: String,
    val bytesReceived: Long,
    val totalBytes: Long?,
)

@Composable
private fun MainReceiverScreen(
    state: ReceiverState,
    connectionSummary: String,
    statusDetail: String,
    awdlAvailability: AwdlAvailability,
    awdlSummary: String,
    backendName: String,
    bleDetail: String,
    bleActive: Boolean,
    deviceName: String,
    visibility: ReceiverVisibility,
    bleArm: BleAdvertArm,
    saveLocation: String,
    activeProgress: ActiveProgressUi?,
    recentTransfers: List<TransferRecord>,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onCancelTransfer: () -> Unit,
    onEditName: () -> Unit,
    onEditVisibility: () -> Unit,
    onOpenDiagnostics: () -> Unit,
) {
    val statusColor by animateColorAsState(
        targetValue = when (state) {
            ReceiverState.DISCOVERABLE, ReceiverState.RECEIVING -> AeroColors.SuccessGreen
            ReceiverState.INITIALISING -> AeroColors.WarningAmber
            ReceiverState.ERROR -> AeroColors.ErrorRed
            ReceiverState.OFFLINE -> AeroColors.TextTertiary
        },
        animationSpec = tween(350),
        label = "statusColor",
    )

    val isRunning = state != ReceiverState.OFFLINE

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 22.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "AEROLINK",
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 3.2.sp,
                color = AeroColors.TextPrimary,
            )
            Text(
                text = "Diagnostics",
                fontSize = 14.sp,
                color = AeroColors.TextSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(onClick = onOpenDiagnostics)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }

        Spacer(modifier = Modifier.height(34.dp))

        // Animated Minimal Halo Beacon
        ReceiverBeacon(
            active = state == ReceiverState.DISCOVERABLE || state == ReceiverState.RECEIVING || state == ReceiverState.INITIALISING,
            color = statusColor,
        )

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = state.label,
            fontSize = 28.sp,
            fontWeight = FontWeight.SemiBold,
            color = AeroColors.TextPrimary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = statusDetail,
            fontSize = 13.sp,
            color = AeroColors.TextSecondary,
            lineHeight = 19.sp,
            modifier = Modifier.padding(horizontal = 12.dp),
        )

        Spacer(modifier = Modifier.height(26.dp))

        // Active transfer progress bar
        if (activeProgress != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(AeroColors.Surface)
                    .border(1.dp, AeroColors.Hairline, RoundedCornerShape(18.dp))
                    .padding(16.dp),
            ) {
                Text(
                    text = "Receiving from ${activeProgress.senderName}",
                    fontSize = 12.sp,
                    color = AeroColors.TextSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = activeProgress.fileName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = AeroColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(10.dp))
                val total = activeProgress.totalBytes
                if (total != null && total > 0L) {
                    LinearProgressIndicator(
                        progress = { (activeProgress.bytesReceived.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                        color = AeroColors.SuccessGreen,
                        trackColor = AeroColors.Hairline,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "${AeroLinkStorage.formatBytes(activeProgress.bytesReceived)} / ${AeroLinkStorage.formatBytes(total)}",
                        fontSize = 12.sp,
                        color = AeroColors.TextSecondary,
                    )
                } else {
                    LinearProgressIndicator(
                        color = AeroColors.SuccessGreen,
                        trackColor = AeroColors.Hairline,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = onCancelTransfer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                ) {
                    Text("Cancel Transfer", color = AeroColors.ErrorRed)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Primary Start / Stop Action
        if (!isRunning) {
            Button(
                onClick = onStart,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AeroColors.TextPrimary,
                    contentColor = AeroColors.Black,
                ),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text("Start Receiving", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            OutlinedButton(
                onClick = onStop,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                Text("Stop Receiving", fontSize = 16.sp, fontWeight = FontWeight.Medium, color = AeroColors.TextPrimary)
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        // Settings group
        SectionLabel("RECEIVER")
        GroupCard {
            SettingRow("Device Name", deviceName, onClick = onEditName)
            RowDivider()
            SettingRow(
                "Visibility",
                if (visibility == ReceiverVisibility.EVERYONE) "Everyone" else "Contacts Only",
                subtitle = "BLE arm: ${bleArm.label}",
                onClick = onEditVisibility,
            )
            RowDivider()
            SettingRow("Save Location", saveLocation, onClick = null)
        }

        Spacer(modifier = Modifier.height(22.dp))

        // Wireless Status group
        SectionLabel("STATUS")
        GroupCard {
            StatusRow("Connection", connectionSummary, statusColor)
            RowDivider()
            StatusRow("Wireless Backend", backendName, AeroColors.TextSecondary)
            RowDivider()
            StatusRow(
                "AWDL Availability",
                awdlSummary,
                when (awdlAvailability) {
                    AwdlAvailability.OPERATIONAL -> AeroColors.SuccessGreen
                    AwdlAvailability.INTERFACE_DEGRADED -> AeroColors.WarningAmber
                    AwdlAvailability.BLOCKED_UNROOTED_STOCK -> AeroColors.ErrorRed
                },
            )
            RowDivider()
            StatusRow(
                "BLE Wake",
                bleDetail,
                if (bleActive) AeroColors.SuccessGreen else AeroColors.TextSecondary,
            )
        }

        Spacer(modifier = Modifier.height(22.dp))

        // Recent transfers
        SectionLabel("RECENT TRANSFERS")
        GroupCard {
            if (recentTransfers.isEmpty()) {
                Text(
                    text = "No transfers yet.",
                    fontSize = 14.sp,
                    color = AeroColors.TextTertiary,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                recentTransfers.take(10).forEachIndexed { idx, record ->
                    if (idx > 0) RowDivider()
                    TransferHistoryRow(record)
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))
    }
}

@Composable
private fun ReceiverBeacon(active: Boolean, color: Color) {
    val transition = rememberInfiniteTransition(label = "beacon")
    val pulse by transition.animateFloat(
        initialValue = 0.65f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "pulse",
    )

    Box(modifier = Modifier.size(112.dp), contentAlignment = Alignment.Center) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val maxR = size.minDimension / 2f
            drawCircle(
                color = color.copy(alpha = if (active) 0.16f * pulse else 0.08f),
                radius = maxR * (if (active) pulse else 0.92f),
                style = Stroke(width = 1.5.dp.toPx()),
            )
            drawCircle(
                color = color.copy(alpha = if (active) 0.30f else 0.12f),
                radius = maxR * 0.64f,
                style = Stroke(width = 1.5.dp.toPx()),
            )
            drawCircle(
                color = color.copy(alpha = if (active) 0.18f else 0.07f),
                radius = maxR * 0.36f,
            )
        }
        Box(
            modifier = Modifier
                .size(16.dp)
                .clip(CircleShape)
                .background(color),
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(start = 6.dp, bottom = 8.dp)) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.3.sp,
            color = AeroColors.TextSecondary,
        )
    }
}

@Composable
private fun GroupCard(content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(AeroColors.Surface)
            .border(1.dp, AeroColors.Hairline, RoundedCornerShape(18.dp)),
    ) {
        content()
    }
}

@Composable
private fun RowDivider() {
    HorizontalDivider(color = AeroColors.Hairline, thickness = 0.75.dp, modifier = Modifier.padding(start = 16.dp))
}

@Composable
private fun SettingRow(
    label: String,
    value: String,
    subtitle: String? = null,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, fontSize = 14.sp, color = AeroColors.TextPrimary)
            if (subtitle != null) {
                Text(text = subtitle, fontSize = 11.sp, color = AeroColors.TextTertiary)
            }
        }
        Text(
            text = if (onClick != null) "$value  ›" else value,
            fontSize = 14.sp,
            color = AeroColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatusRow(label: String, value: String, dotColor: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, fontSize = 14.sp, color = AeroColors.TextPrimary)
        Spacer(modifier = Modifier.width(12.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
            modifier = Modifier.weight(1f),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = value,
                fontSize = 13.sp,
                color = AeroColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TransferHistoryRow(record: TransferRecord) {
    val timeFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val statusColor = when (record.status) {
        TransferStatus.COMPLETED -> AeroColors.SuccessGreen
        TransferStatus.DECLINED, TransferStatus.CANCELLED -> AeroColors.TextSecondary
        TransferStatus.FAILED -> AeroColors.ErrorRed
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = record.fileNames.firstOrNull() ?: record.senderName,
                fontSize = 14.sp,
                color = AeroColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            Text(
                text = record.status.name,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = statusColor,
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
        val suffix = if (record.fileNames.size > 1) " (+${record.fileNames.size - 1} more)" else ""
        Text(
            text = "${record.senderName}$suffix • ${AeroLinkStorage.formatBytes(record.totalBytes)} • ${timeFmt.format(Date(record.timestampMs))}",
            fontSize = 12.sp,
            color = AeroColors.TextSecondary,
        )
    }
}

@Composable
private fun EditDeviceNameDialog(
    currentName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(currentName) }
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(AeroColors.SurfaceElevated)
                .border(1.dp, AeroColors.Hairline, RoundedCornerShape(22.dp))
                .padding(20.dp),
        ) {
            Text("Device Name", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = AeroColors.TextPrimary)
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.length <= 48) draft = it },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = AeroColors.TextPrimary,
                    unfocusedTextColor = AeroColors.TextPrimary,
                    focusedBorderColor = AeroColors.TextPrimary,
                    unfocusedBorderColor = AeroColors.Hairline,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                    Text("Cancel", color = AeroColors.TextPrimary)
                }
                Button(
                    onClick = { onSave(draft) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = AeroColors.TextPrimary, contentColor = AeroColors.Black),
                ) {
                    Text("Save", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun VisibilityPickerDialog(
    currentVisibility: ReceiverVisibility,
    currentBleArm: BleAdvertArm,
    onDismiss: () -> Unit,
    onSelectVisibility: (ReceiverVisibility) -> Unit,
    onSelectBleArm: (BleAdvertArm) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(22.dp))
                .background(AeroColors.SurfaceElevated)
                .border(1.dp, AeroColors.Hairline, RoundedCornerShape(22.dp))
                .padding(20.dp),
        ) {
            Text("Receiver Visibility", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = AeroColors.TextPrimary)
            Spacer(modifier = Modifier.height(12.dp))
            ReceiverVisibility.entries.forEach { vis ->
                val selected = vis == currentVisibility
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectVisibility(vis) }
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (vis == ReceiverVisibility.EVERYONE) "Everyone" else "Contacts Only (requires record)",
                        color = AeroColors.TextPrimary,
                        fontSize = 14.sp,
                    )
                    if (selected) Text("●", color = AeroColors.SuccessGreen)
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text("BLE Wake Payload Format", fontSize = 12.sp, color = AeroColors.TextSecondary, letterSpacing = 0.8.sp)
            Spacer(modifier = Modifier.height(6.dp))
            BleAdvertArm.entries.forEach { arm ->
                val selected = arm == currentBleArm
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectBleArm(arm) }
                        .padding(vertical = 8.dp, horizontal = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(arm.label, color = AeroColors.TextPrimary, fontSize = 13.sp)
                    if (selected) Text("●", color = AeroColors.SuccessGreen)
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
            Button(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AeroColors.TextPrimary, contentColor = AeroColors.Black),
            ) {
                Text("Done", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
