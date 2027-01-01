package com.example.androidsignals

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class SignalTrackingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var repository: SignalRepository
    private var isUpdatingNotification = false

    override fun onCreate() {
        super.onCreate()
        repository = SignalRepository.getInstance(this)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTrackingAndSelf()
            return START_NOT_STICKY
        }

        val hasLocation = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED || ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasLocation) {
            stopTrackingAndSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification(
            pointCount = repository.trackedPath.value.size,
            wifiDbm = repository.wifiState.value.strengthDbm,
            cellDbm = repository.cellularState.value.strengthDbm
        )

        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }

        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundType)
        } catch (_: SecurityException) {
            stopTrackingAndSelf()
            return START_NOT_STICKY
        }

        repository.setBackgroundServiceRunning(true)
        repository.setTracking(true)
        repository.startMonitoring()

        if (!isUpdatingNotification) {
            isUpdatingNotification = true
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            serviceScope.launch {
                combine(
                    repository.trackedPath,
                    repository.wifiState,
                    repository.cellularState
                ) { path, wifi, cell ->
                    Triple(path.size, wifi.strengthDbm, cell.strengthDbm)
                }.collect { (count, wifiDbm, cellDbm) ->
                    nm.notify(NOTIFICATION_ID, buildNotification(count, wifiDbm, cellDbm))
                }
            }
        }

        return START_STICKY
    }

    private fun stopTrackingAndSelf() {
        repository.setBackgroundServiceRunning(false)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        repository.setBackgroundServiceRunning(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Background Signal Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows live status while logging RF signal coverage in the background"
                setShowBadge(false)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(pointCount: Int, wifiDbm: Int?, cellDbm: Int?): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, SignalTrackingService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val wifiPart = wifiDbm?.let { "Wi-Fi $it dBm" } ?: "Wi-Fi --"
        val cellPart = cellDbm?.let { "Cell $it dBm" } ?: "Cell --"
        val text = "$wifiPart · $cellPart · $pointCount mapped cells"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Android Signals logging coverage")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "signal_tracking_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.example.androidsignals.action.START_TRACKING"
        const val ACTION_STOP = "com.example.androidsignals.action.STOP_TRACKING"

        fun start(context: Context) {
            val intent = Intent(context, SignalTrackingService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, SignalTrackingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
