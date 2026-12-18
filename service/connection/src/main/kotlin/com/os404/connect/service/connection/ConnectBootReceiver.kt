package com.os404.connect.service.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.os404.connect.core.database.AppPreferencesRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Re-schedules bounded WorkManager reconnection after device reboot or app update
 * when auto-reconnect is enabled, without starting an unnecessary permanent daemon.
 */
@AndroidEntryPoint
class ConnectBootReceiver : BroadcastReceiver() {

    @Inject
    lateinit var preferencesRepository: AppPreferencesRepository

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val prefs = preferencesRepository.preferences.first()
                if (prefs.autoReconnect) {
                    ReconnectWorker.enqueueWhenNetworkReady(context.applicationContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
