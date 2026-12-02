package com.example.service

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
import com.example.ConnectoApplication
import com.example.MainActivity
import com.example.R
import com.example.network.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class ConnectoConnectionService : Service() {
    companion object {
        const val CHANNEL_LINK = "connecto_active_link"
        const val CHANNEL_TRANSFERS = "connecto_transfers"
        const val CHANNEL_PC_ALERTS = "connecto_pc_alerts"
        const val NOTIF_ID_LINK = 1001

        const val ACTION_START = "com.example.action.START_LINK_SERVICE"
        const val ACTION_DISCONNECT = "com.example.action.DISCONNECT_LINK"

        fun start(context: Context) {
            val intent = Intent(context, ConnectoConnectionService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectoConnectionService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as ConnectoApplication
        if (intent?.action == ACTION_DISCONNECT) {
            app.networkClient.disconnect(userInitiated = true)
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildLinkNotification("Preparing encrypted wireless link...", connected = false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID_LINK,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID_LINK, notif)
        }

        observerJob?.cancel()
        observerJob = serviceScope.launch {
            launch {
                app.networkClient.connectionState.collectLatest { state ->
                    val info = app.networkClient.sessionInfo.value
                    val mgr = getSystemService(NotificationManager::class.java)
                    when (state) {
                        ConnectionState.CONNECTED -> {
                            val latency = if (info.latencyMs > 0) " • ${info.latencyMs} ms" else ""
                            mgr.notify(
                                NOTIF_ID_LINK,
                                buildLinkNotification(
                                    "CONNECTO: Connected to ${info.serverName} (${info.connectionMode})$latency",
                                    connected = true,
                                ),
                            )
                        }
                        ConnectionState.RECONNECTING -> {
                            mgr.notify(
                                NOTIF_ID_LINK,
                                buildLinkNotification("Reconnecting to ${info.serverName}...", connected = false),
                            )
                        }
                        ConnectionState.DISCONNECTED, ConnectionState.REVOKED -> {
                            stopSelf()
                        }
                        else -> Unit
                    }
                }
            }
            launch {
                var lastNotifiedId = ""
                app.networkClient.incomingNotifications.collectLatest { items ->
                    val latest = items.firstOrNull() ?: return@collectLatest
                    if (latest.id != lastNotifiedId) {
                        lastNotifiedId = latest.id
                        postPcAlertNotification(latest.title, latest.body)
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun buildLinkNotification(text: String, connected: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ConnectoConnectionService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_LINK)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (connected) "CONNECTO Link Active" else "CONNECTO Link")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, "Disconnect", disconnectIntent)
            .build()
    }

    private fun postPcAlertNotification(title: String, body: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        val notif = NotificationCompat.Builder(this, CHANNEL_PC_ALERTS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .build()
        mgr.notify((System.currentTimeMillis() and 0x7FFF).toInt() + 2000, notif)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_LINK,
                    getString(R.string.service_notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { description = getString(R.string.service_notification_channel_desc) },
            )
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_TRANSFERS,
                    getString(R.string.transfer_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = getString(R.string.transfer_notification_channel_desc) },
            )
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_PC_ALERTS,
                    getString(R.string.pc_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply { description = getString(R.string.pc_notification_channel_desc) },
            )
        }
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }
}
