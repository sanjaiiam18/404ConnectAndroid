package com.os404.connect.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.connectPrefsDataStore: DataStore<Preferences> by preferencesDataStore(name = "connect_preferences")

enum class ClipboardDirection(val wireName: String, val label: String) {
    BIDIRECTIONAL("bidirectional", "Bidirectional"),
    SEND_ONLY("send_only", "Android → 404OS"),
    RECEIVE_ONLY("receive_only", "404OS → Android");

    companion object {
        fun fromWireName(value: String?): ClipboardDirection =
            entries.firstOrNull { it.wireName == value } ?: BIDIRECTIONAL
    }
}

data class UserPreferences(
    val onboardingCompleted: Boolean = false,
    val localDeviceName: String? = null,
    val themeMode: String = "system",
    val autoReconnect: Boolean = true,
    val foregroundServiceEnabled: Boolean = false,
    val clipboardSyncEnabled: Boolean = false,
    val clipboardDirection: String = "bidirectional",
    val clipboardMaxBytes: Int = 32768,
    val notificationsSyncEnabled: Boolean = false,
    val notificationShowBody: Boolean = true,
    val notificationSyncDismiss: Boolean = true,
    val notificationQuietMode: Boolean = false,
    val fileTransferEnabled: Boolean = false,
    val autoAcceptFiles: Boolean = true,
    val downloadDirectoryUri: String? = null,
    val deviceStatusSyncEnabled: Boolean = true,
    val mediaIntegrationEnabled: Boolean = false,
    val cameraStreamingEnabled: Boolean = false,
    val cameraPreferredResolution: String = "720p",
    val cameraPreferredFps: Int = 30,
    val screenMirrorEnabled: Boolean = false,
    val screenMirrorQuality: String = "balanced",
    val browserSharingEnabled: Boolean = true,
    val saveLinkHistory: Boolean = false,
    val callsSmsEnabled: Boolean = false,
    val remoteInputEnabled: Boolean = false
)

@Singleton
class AppPreferencesRepository @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val ONBOARDING_COMPLETED = booleanPreferencesKey("onboarding_completed")
        val LOCAL_DEVICE_NAME = stringPreferencesKey("local_device_name")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val FOREGROUND_SERVICE = booleanPreferencesKey("foreground_service_enabled")
        val CLIPBOARD_SYNC = booleanPreferencesKey("clipboard_sync_enabled")
        val CLIPBOARD_DIRECTION = stringPreferencesKey("clipboard_direction")
        val CLIPBOARD_MAX_BYTES = intPreferencesKey("clipboard_max_bytes")
        val NOTIFICATIONS_SYNC = booleanPreferencesKey("notifications_sync_enabled")
        val NOTIFICATION_SHOW_BODY = booleanPreferencesKey("notification_show_body")
        val NOTIFICATION_SYNC_DISMISS = booleanPreferencesKey("notification_sync_dismiss")
        val NOTIFICATION_QUIET_MODE = booleanPreferencesKey("notification_quiet_mode")
        val FILE_TRANSFER = booleanPreferencesKey("file_transfer_enabled")
        val AUTO_ACCEPT_FILES = booleanPreferencesKey("auto_accept_files")
        val DOWNLOAD_DIR_URI = stringPreferencesKey("download_directory_uri")
        val DEVICE_STATUS_SYNC = booleanPreferencesKey("device_status_sync_enabled")
        val MEDIA_INTEGRATION = booleanPreferencesKey("media_integration_enabled")
        val CAMERA_STREAMING = booleanPreferencesKey("camera_streaming_enabled")
        val CAMERA_RES = stringPreferencesKey("camera_preferred_resolution")
        val CAMERA_FPS = intPreferencesKey("camera_preferred_fps")
        val SCREEN_MIRROR = booleanPreferencesKey("screen_mirror_enabled")
        val SCREEN_MIRROR_QUALITY = stringPreferencesKey("screen_mirror_quality")
        val BROWSER_SHARING = booleanPreferencesKey("browser_sharing_enabled")
        val SAVE_LINK_HISTORY = booleanPreferencesKey("save_link_history")
        val CALLS_SMS = booleanPreferencesKey("calls_sms_enabled")
        val REMOTE_INPUT = booleanPreferencesKey("remote_input_enabled")
    }

    val preferences: Flow<UserPreferences> = context.connectPrefsDataStore.data.map { prefs ->
        UserPreferences(
            onboardingCompleted = prefs[Keys.ONBOARDING_COMPLETED] ?: false,
            localDeviceName = prefs[Keys.LOCAL_DEVICE_NAME],
            themeMode = prefs[Keys.THEME_MODE] ?: "system",
            autoReconnect = prefs[Keys.AUTO_RECONNECT] ?: true,
            foregroundServiceEnabled = prefs[Keys.FOREGROUND_SERVICE] ?: false,
            clipboardSyncEnabled = prefs[Keys.CLIPBOARD_SYNC] ?: false,
            clipboardDirection = prefs[Keys.CLIPBOARD_DIRECTION] ?: "bidirectional",
            clipboardMaxBytes = prefs[Keys.CLIPBOARD_MAX_BYTES] ?: 32768,
            notificationsSyncEnabled = prefs[Keys.NOTIFICATIONS_SYNC] ?: false,
            notificationShowBody = prefs[Keys.NOTIFICATION_SHOW_BODY] ?: true,
            notificationSyncDismiss = prefs[Keys.NOTIFICATION_SYNC_DISMISS] ?: true,
            notificationQuietMode = prefs[Keys.NOTIFICATION_QUIET_MODE] ?: false,
            fileTransferEnabled = prefs[Keys.FILE_TRANSFER] ?: false,
            autoAcceptFiles = prefs[Keys.AUTO_ACCEPT_FILES] ?: true,
            downloadDirectoryUri = prefs[Keys.DOWNLOAD_DIR_URI],
            deviceStatusSyncEnabled = prefs[Keys.DEVICE_STATUS_SYNC] ?: true,
            mediaIntegrationEnabled = prefs[Keys.MEDIA_INTEGRATION] ?: false,
            cameraStreamingEnabled = prefs[Keys.CAMERA_STREAMING] ?: false,
            cameraPreferredResolution = prefs[Keys.CAMERA_RES] ?: "720p",
            cameraPreferredFps = prefs[Keys.CAMERA_FPS] ?: 30,
            screenMirrorEnabled = prefs[Keys.SCREEN_MIRROR] ?: false,
            screenMirrorQuality = prefs[Keys.SCREEN_MIRROR_QUALITY] ?: "balanced",
            browserSharingEnabled = prefs[Keys.BROWSER_SHARING] ?: true,
            saveLinkHistory = prefs[Keys.SAVE_LINK_HISTORY] ?: false,
            callsSmsEnabled = prefs[Keys.CALLS_SMS] ?: false,
            remoteInputEnabled = prefs[Keys.REMOTE_INPUT] ?: false
        )
    }

    suspend fun setOnboardingCompleted(completed: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.ONBOARDING_COMPLETED] = completed }
    }

    suspend fun setLocalDeviceName(name: String) {
        context.connectPrefsDataStore.edit { it[Keys.LOCAL_DEVICE_NAME] = name.trim() }
    }

    suspend fun setThemeMode(mode: String) {
        context.connectPrefsDataStore.edit { it[Keys.THEME_MODE] = mode }
    }

    suspend fun setAutoReconnect(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.AUTO_RECONNECT] = enabled }
    }

    suspend fun setForegroundServiceEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.FOREGROUND_SERVICE] = enabled }
    }

    suspend fun setClipboardSyncEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.CLIPBOARD_SYNC] = enabled }
    }

    suspend fun setClipboardDirection(direction: String) {
        context.connectPrefsDataStore.edit { it[Keys.CLIPBOARD_DIRECTION] = direction }
    }

    suspend fun setClipboardMaxBytes(maxBytes: Int) {
        context.connectPrefsDataStore.edit {
            it[Keys.CLIPBOARD_MAX_BYTES] = maxBytes.coerceIn(256, 32768)
        }
    }

    suspend fun setNotificationsSyncEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.NOTIFICATIONS_SYNC] = enabled }
    }

    suspend fun setNotificationShowBody(showBody: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.NOTIFICATION_SHOW_BODY] = showBody }
    }

    suspend fun setNotificationSyncDismiss(syncDismiss: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.NOTIFICATION_SYNC_DISMISS] = syncDismiss }
    }

    suspend fun setNotificationQuietMode(quiet: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.NOTIFICATION_QUIET_MODE] = quiet }
    }

    suspend fun setFileTransferEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.FILE_TRANSFER] = enabled }
    }

    suspend fun setAutoAcceptFiles(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.AUTO_ACCEPT_FILES] = enabled }
    }

    suspend fun setDownloadDirectoryUri(uri: String?) {
        context.connectPrefsDataStore.edit {
            if (uri == null) it.remove(Keys.DOWNLOAD_DIR_URI) else it[Keys.DOWNLOAD_DIR_URI] = uri
        }
    }

    suspend fun setDeviceStatusSyncEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.DEVICE_STATUS_SYNC] = enabled }
    }

    suspend fun setMediaIntegrationEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.MEDIA_INTEGRATION] = enabled }
    }

    suspend fun setCameraStreamingEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.CAMERA_STREAMING] = enabled }
    }

    suspend fun setCameraResolution(res: String) {
        context.connectPrefsDataStore.edit { it[Keys.CAMERA_RES] = res }
    }

    suspend fun setCameraFps(fps: Int) {
        context.connectPrefsDataStore.edit { it[Keys.CAMERA_FPS] = fps.coerceIn(10, 60) }
    }

    suspend fun setScreenMirrorEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.SCREEN_MIRROR] = enabled }
    }

    suspend fun setScreenMirrorQuality(quality: String) {
        context.connectPrefsDataStore.edit { it[Keys.SCREEN_MIRROR_QUALITY] = quality }
    }

    suspend fun setBrowserSharingEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.BROWSER_SHARING] = enabled }
    }

    suspend fun setSaveLinkHistory(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.SAVE_LINK_HISTORY] = enabled }
    }

    suspend fun setCallsSmsEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.CALLS_SMS] = enabled }
    }

    suspend fun setRemoteInputEnabled(enabled: Boolean) {
        context.connectPrefsDataStore.edit { it[Keys.REMOTE_INPUT] = enabled }
    }
}
