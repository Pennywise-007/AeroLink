package com.aerolink.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.aerolink.files.AeroLinkStorage
import com.aerolink.transport.IncomingConsentRequest
import com.aerolink.ui.theme.AeroColors

@Composable
fun IncomingConsentDialog(
    request: IncomingConsentRequest,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
) {
    val proposal = request.proposal
    Dialog(onDismissRequest = onDecline) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(AeroColors.SurfaceElevated)
                .border(1.dp, AeroColors.Hairline, RoundedCornerShape(24.dp))
                .padding(24.dp),
        ) {
            Text(
                text = "INCOMING AIRDROP",
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
                color = AeroColors.TextSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = proposal.senderName,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = AeroColors.TextPrimary,
            )
            if (proposal.senderModel.isNotBlank()) {
                Text(
                    text = proposal.senderModel,
                    fontSize = 13.sp,
                    color = AeroColors.TextSecondary,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))

            val shownFiles = proposal.files.take(4)
            if (shownFiles.isEmpty()) {
                Text(
                    text = "${proposal.itemsCount} item(s) • ${AeroLinkStorage.formatBytes(request.totalDeclaredBytes)}",
                    fontSize = 14.sp,
                    color = AeroColors.TextPrimary,
                )
            } else {
                shownFiles.forEach { file ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 3.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = file.name,
                            fontSize = 14.sp,
                            color = AeroColors.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                        )
                        Text(
                            text = AeroLinkStorage.formatBytes(file.sizeBytes),
                            fontSize = 13.sp,
                            color = AeroColors.TextSecondary,
                        )
                    }
                }
                if (proposal.files.size > 4) {
                    Text(
                        text = "+${proposal.files.size - 4} more file(s)",
                        fontSize = 12.sp,
                        color = AeroColors.TextSecondary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDecline,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Text("Decline", color = AeroColors.TextPrimary)
                }
                Button(
                    onClick = onAccept,
                    modifier = Modifier.weight(1f).height(48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AeroColors.SuccessGreen,
                        contentColor = AeroColors.Black,
                    ),
                ) {
                    Text("Accept", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
