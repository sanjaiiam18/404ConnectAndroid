package com.os404.connect.service.synchronization

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import com.os404.connect.core.protocol.DeviceStatusUpdatePayload
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface DeviceStatusProvider {
    fun collect(activePlugins: List<String>, connectionState: String): DeviceStatusUpdatePayload
}

@Singleton
class AndroidDeviceStatusProvider @Inject constructor(
    @ApplicationContext private val context: Context
) : DeviceStatusProvider {

    override fun collect(
        activePlugins: List<String>,
        connectionState: String
    ): DeviceStatusUpdatePayload {
        val (batteryPct, charging) = readBattery()
        val (wifiConnected, signalDbm) = readWifi()
        val model = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
            .joinToString(" ")
            .trim()
            .ifEmpty { "Android" }

        return DeviceStatusUpdatePayload(
            online = true,
            batteryPercent = batteryPct,
            charging = charging,
            deviceModel = model,
            connectionState = connectionState,
            lastSyncUnix = System.currentTimeMillis() / 1000L,
            wifiConnected = wifiConnected,
            wifiSsid = null,
            signalStrengthDbm = signalDbm,
            activePlugins = activePlugins
        )
    }

    private fun readBattery(): Pair<Int?, Boolean?> {
        return runCatching {
            val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else null
            val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            pct to isCharging
        }.getOrElse { null to null }
    }

    @Suppress("DEPRECATION")
    private fun readWifi(): Pair<Boolean?, Int?> {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val hasWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val rssi = if (hasWifi) wm?.connectionInfo?.rssi?.takeIf { it in -120..-1 } else null
            hasWifi to rssi
        }.getOrElse { null to null }
    }
}
