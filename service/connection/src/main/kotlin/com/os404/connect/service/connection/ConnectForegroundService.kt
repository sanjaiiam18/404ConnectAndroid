package com.os404.connect.service.connection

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
import com.os404.connect.core.common.model.ConnectionState
import com.os404.connect.core.network.MtlsSessionController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * User-visible foreground service (`connectedDevice`) started ONLY while actively connected
 * or reconnecting to a paired 404OS device and permitted by user preferences + Android OS rules.
 */
@AndroidEntryPoint
class ConnectForegroundService : Service() {

    @Inject
    lateinit var sessionController: MtlsSessionController

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        observeConnectionForNotification()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            serviceScope.launch {
                sessionController.disconnectGracefully("disconnected from notification")
                stopSelf()
            }
            return START_NOT_STICKY
        }

        val notification = buildNotification(
            title = "404 Connect",
            text = "Maintaining encrypted 404OS session"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun observeConnectionForNotification() {
        serviceScope.launch {
            combine(
                sessionController.connectionState,
                sessionController.connectedDevice
            ) { state, device -> state to device }
                .collect { (state, device) ->
                    when (state) {
                        ConnectionState.CONNECTED -> {
                            val name = device?.deviceName ?: "404OS"
                            updateNotification("Connected to $name", "Encrypted connection active")
                        }
                        ConnectionState.RECONNECTING -> {
                            updateNotification("Reconnecting to 404OS", "Waiting for peer on local network")
                        }
                        ConnectionState.DISCONNECTED,
                        ConnectionState.ERROR -> {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                        else -> Unit
                    }
                }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "404 Connect Session",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows active encrypted connection status with 404OS"
        }
        nm.createNotificationChannel(channel)
    }

    private fun updateNotification(title: String, text: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(title, text))
    }

    private fun buildNotification(title: String, text: String): Notification {
        val disconnectIntent = Intent(this, ConnectForegroundService::class.java).apply {
            action = ACTION_DISCONNECT
        }
        val disconnectPending = PendingIntent.getService(
            this,
            101,
            disconnectIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val launchPending = launchIntent?.let {
            PendingIntent.getActivity(
                this,
                100,
                it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launchPending)
            .addAction(0, "Disconnect", disconnectPending)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "404connect_session"
        private const val NOTIFICATION_ID = 4041
        const val ACTION_DISCONNECT = "com.os404.connect.ACTION_DISCONNECT"

        fun start(context: Context) {
            val intent = Intent(context, ConnectForegroundService::class.java)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ConnectForegroundService::class.java))
        }
    }
}
