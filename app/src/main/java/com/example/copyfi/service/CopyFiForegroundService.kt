package com.example.copyfi.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.copyfi.CopyFiApp
import com.example.copyfi.MainActivity
import com.example.copyfi.R
import com.example.copyfi.util.PathUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps CopyFi's LAN HTTP/WebDAV server, UDP multicast discovery, and active transfers alive
 * in the background (Android equivalent of CopyFi Desktop's System Tray background mode).
 */
class CopyFiForegroundService : Service() {
    companion object {
        const val CHANNEL_STATUS = "copyfi_status"
        const val CHANNEL_ALERTS = "copyfi_alerts"
        const val NOTIF_ID = 38526

        const val ACTION_START = "com.example.copyfi.ACTION_START"
        const val ACTION_STOP = "com.example.copyfi.ACTION_STOP"
        const val ACTION_PAUSE_ALL = "com.example.copyfi.ACTION_PAUSE_ALL"
        const val ACTION_RESUME_ALL = "com.example.copyfi.ACTION_RESUME_ALL"

        fun start(context: Context) {
            val intent = Intent(context, CopyFiForegroundService::class.java).apply {
                action = ACTION_START
            }
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, CopyFiForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stateJob: Job? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels()
        acquireWifiLocks()
        val engine = (application as CopyFiApp).engine
        engine.start()
        observeEngine()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val engine = (application as CopyFiApp).engine
        when (intent?.action) {
            ACTION_STOP -> {
                engine.stop()
                releaseWifiLocks()
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_ALL -> engine.pauseAllTransfers()
            ACTION_RESUME_ALL -> engine.resumeAllTransfers()
            else -> engine.start()
        }
        val notif = buildNotification(
            title = "CopyFi ready",
            text = "Ready on ${engine.primaryIp.value}",
            activeCount = engine.activeTransfers.value.size,
            resumableCount = engine.resumableTransfers.value.size,
        )
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun observeEngine() {
        val engine = (application as CopyFiApp).engine
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        stateJob?.cancel()
        stateJob = scope.launch {
            kotlinx.coroutines.flow.combine(
                engine.primaryIp,
                engine.actualSharePort,
                engine.activeTransfers,
                engine.resumableTransfers,
                engine.pairedSessions,
            ) { ip, port, active, resumable, sessions ->
                val activeFirst = active.firstOrNull()
                val title = when {
                    activeFirst != null -> {
                        val dir = if (activeFirst.direction == "incoming") "Receiving" else "Sending"
                        "$dir ${activeFirst.file_count} item(s)"
                    }
                    sessions.isNotEmpty() -> "CopyFi · Paired with ${sessions.first().peer_name}"
                    else -> "CopyFi running in background"
                }
                val text = when {
                    activeFirst != null -> {
                        val pct = if (activeFirst.total_bytes > 0) ((activeFirst.bytes_done * 100L) / activeFirst.total_bytes).toInt() else 0
                        "$pct% · ${PathUtils.formatBytes(activeFirst.bytes_done)} / ${PathUtils.formatBytes(activeFirst.total_bytes)} · ${PathUtils.formatSpeed(activeFirst.speed)}"
                    }
                    resumable.isNotEmpty() -> "$ip:$port · ${resumable.size} paused transfer(s) ready to resume"
                    else -> "Ready on ${ip} · Open to send or receive"
                }
                Triple(title, text, Pair(active.size, resumable.size))
            }.collect { (title, text, counts) ->
                try {
                    nm.notify(NOTIF_ID, buildNotification(title, text, counts.first, counts.second))
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun buildNotification(
        title: String,
        text: String,
        activeCount: Int,
        resumableCount: Int,
    ): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopPi = PendingIntent.getService(
            this,
            1,
            Intent(this, CopyFiForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(contentPi)

        if (activeCount > 0) {
            val pausePi = PendingIntent.getService(
                this,
                2,
                Intent(this, CopyFiForegroundService::class.java).apply { action = ACTION_PAUSE_ALL },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "Pause All", pausePi)
        } else if (resumableCount > 0) {
            val resumePi = PendingIntent.getService(
                this,
                3,
                Intent(this, CopyFiForegroundService::class.java).apply { action = ACTION_RESUME_ALL },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(0, "Resume All", resumePi)
        }
        builder.addAction(0, "Stop", stopPi)
        return builder.build()
    }

    private fun acquireWifiLocks() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            @Suppress("DEPRECATION")
            val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm.createWifiLock(lockMode, "CopyFi:TransferLock").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = wm.createMulticastLock("CopyFi:DiscoveryMulticast").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiLocks() {
        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {
        }
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Exception) {
        }
        wifiLock = null
        multicastLock = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val engine = (application as CopyFiApp).engine
        engine.pauseAllTransfers()
        engine.stop()
        releaseWifiLocks()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    private fun ensureChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_STATUS,
                "CopyFi Background Server & Transfers",
                NotificationManager.IMPORTANCE_LOW,
            ),
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                "CopyFi Pairing & Transfer Alerts",
                NotificationManager.IMPORTANCE_HIGH,
            ),
        )
    }

    override fun onDestroy() {
        stateJob?.cancel()
        scope.cancel()
        releaseWifiLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
