package com.openaudiohub.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.openaudiohub.app.MainActivity
import com.openaudiohub.app.data.AncMode

/**
 * Foreground Service (`connectedDevice`) displaying live L/R/Case battery telemetry,
 * active codec badge, and quick ANC/Ambient/Off toggle actions in the notification shade.
 */
class OpenAudioHubService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CYCLE_ANC -> {
                val nextMode = QuickTileStateBus.cycleAncMode()
                QuickTileStateBus.onAncModeRequested?.invoke(nextMode)
                updateNotification(
                    deviceName = QuickTileStateBus.deviceName,
                    batterySummary = QuickTileStateBus.batterySummary,
                    codec = QuickTileStateBus.activeCodec,
                    ancMode = nextMode
                )
                return START_STICKY
            }
            else -> {
                val deviceName = intent?.getStringExtra(EXTRA_DEVICE_NAME) ?: QuickTileStateBus.deviceName
                val batterySummary = intent?.getStringExtra(EXTRA_BATTERY) ?: QuickTileStateBus.batterySummary
                val codec = intent?.getStringExtra(EXTRA_CODEC) ?: QuickTileStateBus.activeCodec
                val ancName = intent?.getStringExtra(EXTRA_ANC_MODE)
                val ancMode = ancName?.let { runCatching { AncMode.valueOf(it) }.getOrNull() }
                    ?: QuickTileStateBus.currentAncMode

                QuickTileStateBus.update(deviceName, batterySummary, codec, ancMode)
                val notif = buildNotification(deviceName, batterySummary, codec, ancMode)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notif)
                }
            }
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Connected Audio Hardware",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Live battery, codec, and ANC controls for connected headphones"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
    }

    private fun updateNotification(
        deviceName: String,
        batterySummary: String,
        codec: String,
        ancMode: AncMode
    ) {
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.notify(NOTIFICATION_ID, buildNotification(deviceName, batterySummary, codec, ancMode))
    }

    private fun buildNotification(
        deviceName: String,
        batterySummary: String,
        codec: String,
        ancMode: AncMode
    ): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cycleAncIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, OpenAudioHubService::class.java).apply { action = ACTION_CYCLE_ANC },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .setContentTitle(deviceName)
            .setContentText("$batterySummary • $codec • ${ancMode.label}")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "Cycle ANC (${ancMode.label})", cycleAncIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "openaudiohub_connected_device"
        const val NOTIFICATION_ID = 4101
        const val ACTION_STOP = "com.openaudiohub.app.ACTION_STOP_SERVICE"
        const val ACTION_CYCLE_ANC = "com.openaudiohub.app.ACTION_CYCLE_ANC"
        const val EXTRA_DEVICE_NAME = "device_name"
        const val EXTRA_BATTERY = "battery_summary"
        const val EXTRA_CODEC = "active_codec"
        const val EXTRA_ANC_MODE = "anc_mode"

        fun startOrUpdate(
            context: Context,
            deviceName: String,
            batterySummary: String,
            codec: String,
            ancMode: AncMode
        ) {
            val intent = Intent(context, OpenAudioHubService::class.java).apply {
                putExtra(EXTRA_DEVICE_NAME, deviceName)
                putExtra(EXTRA_BATTERY, batterySummary)
                putExtra(EXTRA_CODEC, codec)
                putExtra(EXTRA_ANC_MODE, ancMode.name)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}

/**
 * In-process reactive bridge synchronizing the Quick Settings Tile, Foreground Service,
 * and MainViewModel without leaking Context references.
 */
object QuickTileStateBus {
    @Volatile var deviceName: String = "OpenAudioHub"
    @Volatile var batterySummary: String = "No Headset"
    @Volatile var activeCodec: String = "—"
    @Volatile var currentAncMode: AncMode = AncMode.ANC_ON
    @Volatile var onAncModeRequested: ((AncMode) -> Unit)? = null

    fun update(name: String, batt: String, codec: String, anc: AncMode) {
        deviceName = name
        batterySummary = batt
        activeCodec = codec
        currentAncMode = anc
    }

    fun cycleAncMode(): AncMode {
        val next = when (currentAncMode) {
            AncMode.ANC_ON -> AncMode.TRANSPARENCY
            AncMode.TRANSPARENCY -> AncMode.OFF
            AncMode.OFF -> AncMode.ANC_ON
        }
        currentAncMode = next
        return next
    }
}
