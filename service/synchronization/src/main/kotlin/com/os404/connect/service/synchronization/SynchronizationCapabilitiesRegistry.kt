package com.os404.connect.service.synchronization

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class CapabilitySyncStatus(
    val id: String,
    val title: String,
    val description: String,
    val enabledInPreferences: Boolean,
    val permissionGranted: Boolean,
    val phaseNote: String
)

/**
 * Tracks synchronization capabilities and permission readiness for Phase 3 features
 * (clipboard, notifications, file transfer, media) without simulating sync traffic.
 */
@Singleton
class SynchronizationCapabilitiesRegistry @Inject constructor(
    @ApplicationContext private val context: Context
) {
    fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return enabled.split(':').any { componentStr ->
            ComponentName.unflattenFromString(componentStr)?.packageName == context.packageName
        }
    }
}
