package com.aerolink.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aerolink.diagnostics.DiagnosticReport
import com.aerolink.diagnostics.DiagnosticStage
import com.aerolink.diagnostics.DiagnosticStatus
import com.aerolink.ui.theme.AeroColors

@Composable
fun DiagnosticsScreen(
    report: DiagnosticReport?,
    loopbackResult: String?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRunLoopbackTest: () -> Unit,
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(AeroColors.Black)
            .padding(horizontal = 20.dp),
    ) {
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "← Back",
                fontSize = 15.sp,
                color = AeroColors.TextSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onBack)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            )
            Text(
                text = "DIAGNOSTICS",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.6.sp,
                color = AeroColors.TextPrimary,
            )
            Text(
                text = "Refresh",
                fontSize = 15.sp,
                color = AeroColors.TextPrimary,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onRefresh)
                    .padding(vertical = 6.dp, horizontal = 4.dp),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (report == null) {
            Text("Running read-only hardware probe...", color = AeroColors.TextSecondary)
            return
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f),
        ) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(AeroColors.Surface)
                        .border(1.dp, AeroColors.Hairline, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        text = "PIPELINE VERIFICATION",
                        fontSize = 11.sp,
                        letterSpacing = 1.2.sp,
                        color = AeroColors.TextSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Each stage is marked Verified only when backed by live runtime evidence.",
                        fontSize = 13.sp,
                        color = AeroColors.TextSecondary,
                    )
                }
            }

            items(report.stages, key = { it.id }) { stage ->
                StageCard(stage)
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(AeroColors.Surface)
                        .border(1.dp, AeroColors.Hairline, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        text = "PROTOCOL STACK SELF-TEST (LOOPBACK)",
                        fontSize = 11.sp,
                        letterSpacing = 1.2.sp,
                        color = AeroColors.TextSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tests TLS /Discover, /Ask, and DVZip+CPIO /Upload locally on 127.0.0.1 only. Does not substitute AWDL or expose any network port.",
                        fontSize = 13.sp,
                        color = AeroColors.TextSecondary,
                    )
                    if (loopbackResult != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = loopbackResult,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = when {
                                loopbackResult.startsWith("PASS") -> AeroColors.SuccessGreen
                                loopbackResult.startsWith("FAIL") -> AeroColors.ErrorRed
                                else -> AeroColors.TextPrimary
                            },
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onRunLoopbackTest,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AeroColors.TextPrimary,
                            contentColor = AeroColors.Black,
                        ),
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                    ) {
                        Text("Run Protocol Self-Test", fontWeight = FontWeight.Medium)
                    }
                }
            }

            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .background(AeroColors.Surface)
                        .border(1.dp, AeroColors.Hairline, RoundedCornerShape(18.dp))
                        .padding(16.dp),
                ) {
                    Text(
                        text = "NETWORK INTERFACES (${report.hardware.interfaces.size})",
                        fontSize = 11.sp,
                        letterSpacing = 1.2.sp,
                        color = AeroColors.TextSecondary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (report.hardware.interfaces.isEmpty()) {
                        Text("No interfaces reported", fontSize = 13.sp, color = AeroColors.TextTertiary)
                    } else {
                        report.hardware.interfaces.forEach { iface ->
                            val tag = if (iface.isAwdlCandidate) " [AWDL]" else ""
                            Text(
                                text = "${iface.name}$tag  up=${iface.isUp}  mcast=${iface.supportsMulticast}",
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                color = if (iface.isAwdlCandidate) AeroColors.SuccessGreen else AeroColors.TextPrimary,
                            )
                            if (iface.linkLocalIpv6 != null) {
                                Text(
                                    text = "  ${iface.linkLocalIpv6}",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = AeroColors.TextSecondary,
                                )
                            }
                        }
                    }
                }
            }

            item {
                OutlinedButton(
                    onClick = {
                        val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cb?.setPrimaryClip(ClipData.newPlainText("AeroLink Diagnostics", report.toPlainTextReport()))
                        Toast.makeText(context, "Diagnostic report copied", Toast.LENGTH_SHORT).show()
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) {
                    Text("Copy Full Diagnostic Report", color = AeroColors.TextPrimary)
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun StageCard(stage: DiagnosticStage) {
    val dotColor: Color = when (stage.status) {
        DiagnosticStatus.VERIFIED -> AeroColors.SuccessGreen
        DiagnosticStatus.PARTIAL -> AeroColors.WarningAmber
        DiagnosticStatus.BLOCKED -> AeroColors.ErrorRed
        DiagnosticStatus.NOT_VERIFIED -> AeroColors.TextTertiary
    }
    val statusLabel = when (stage.status) {
        DiagnosticStatus.VERIFIED -> "VERIFIED"
        DiagnosticStatus.PARTIAL -> "PARTIAL"
        DiagnosticStatus.BLOCKED -> "BLOCKED"
        DiagnosticStatus.NOT_VERIFIED -> "UNVERIFIED"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AeroColors.Surface)
            .border(1.dp, AeroColors.Hairline, RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = stage.title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = AeroColors.TextPrimary,
                )
            }
            Text(
                text = statusLabel,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.0.sp,
                color = dotColor,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = stage.summary, fontSize = 13.sp, color = AeroColors.TextPrimary)
        Spacer(modifier = Modifier.height(3.dp))
        Text(text = stage.evidence, fontSize = 12.sp, color = AeroColors.TextSecondary, lineHeight = 16.sp)
    }
}
