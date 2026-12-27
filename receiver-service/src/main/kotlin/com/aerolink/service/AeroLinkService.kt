package com.aerolink.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aerolink.files.AeroLinkStorage
import com.aerolink.transport.IncomingConsentRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service keeping BLE Continuity wake / AWDL receiver alive and posting
 * actionable incoming-transfer consent notifications (Accept / Decline).
 */
class AeroLinkService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: AeroLinkController

    override fun onCreate() {
        super.onCreate()
        controller = AeroLinkController.get(this)
        ensureChannels()

        serviceScope.launch {
            controller.snapshot.collect { snap ->
                val mgr = getSystemService(NotificationManager::class.java)
                mgr?.notify(NOTIF_ID_STATUS, buildStatusNotification(snap.state.label, snap.connectionSummary))
            }
        }
        serviceScope.launch {
            controller.pendingConsent.collect { request ->
                val mgr = getSystemService(NotificationManager::class.java)
                if (request != null) {
                    mgr?.notify(NOTIF_ID_CONSENT, buildConsentNotification(request))
                } else {
                    mgr?.cancel(NOTIF_ID_CONSENT)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val notification = buildStatusNotification("Initialising", "Starting AeroLink receiver")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIF_ID_STATUS,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                    )
                } else {
                    startForeground(NOTIF_ID_STATUS, notification)
                }
                Thread { controller.startReceiverPipeline() }.start()
            }
            ACTION_STOP -> {
                controller.stopReceiverPipeline()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_ACCEPT -> {
                val txId = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (txId != null) controller.respondToConsent(txId, accept = true)
            }
            ACTION_DECLINE -> {
                val txId = intent.getStringExtra(EXTRA_TRANSFER_ID)
                if (txId != null) controller.respondToConsent(txId, accept = false)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannels() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        val statusChannel = NotificationChannel(
            CHANNEL_STATUS,
            "AeroLink Receiver Status",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Persistent status while AeroLink receiver is active"
        }
        val consentChannel = NotificationChannel(
            CHANNEL_CONSENT,
            "Incoming AirDrop Transfers",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Prompts for permission before accepting incoming files"
        }
        mgr.createNotificationChannel(statusChannel)
        mgr.createNotificationChannel(consentChannel)
    }

    private fun buildStatusNotification(title: String, text: String): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentPi = launchIntent?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val stopIntent = Intent(this, AeroLinkService::class.java).apply { action = ACTION_STOP }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("AeroLink — $title")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentPi)
            .addAction(0, "Stop", stopPi)
            .build()
    }

    private fun buildConsentNotification(request: IncomingConsentRequest): Notification {
        val txId = request.proposal.transferId
        val fileCount = request.proposal.files.size.coerceAtLeast(request.proposal.itemsCount)
        val firstFile = request.proposal.files.firstOrNull()?.name ?: "$fileCount item(s)"
        val sizeText = AeroLinkStorage.formatBytes(request.totalDeclaredBytes)

        val acceptPi = PendingIntent.getService(
            this,
            2,
            Intent(this, AeroLinkService::class.java).apply {
                action = ACTION_ACCEPT
                putExtra(EXTRA_TRANSFER_ID, txId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val declinePi = PendingIntent.getService(
            this,
            3,
            Intent(this, AeroLinkService::class.java).apply {
                action = ACTION_DECLINE
                putExtra(EXTRA_TRANSFER_ID, txId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        return NotificationCompat.Builder(this, CHANNEL_CONSENT)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("AirDrop from ${request.proposal.senderName}")
            .setContentText("$firstFile • $sizeText")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Decline", declinePi)
            .addAction(0, "Accept", acceptPi)
            .build()
    }

    companion object {
        const val ACTION_START = "com.aerolink.service.START"
        const val ACTION_STOP = "com.aerolink.service.STOP"
        const val ACTION_ACCEPT = "com.aerolink.service.ACCEPT"
        const val ACTION_DECLINE = "com.aerolink.service.DECLINE"
        const val EXTRA_TRANSFER_ID = "transfer_id"

        private const val CHANNEL_STATUS = "aerolink_status"
        private const val CHANNEL_CONSENT = "aerolink_consent"
        private const val NOTIF_ID_STATUS = 1001
        private const val NOTIF_ID_CONSENT = 1002
    }
}
