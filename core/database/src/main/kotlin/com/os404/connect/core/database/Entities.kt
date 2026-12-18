package com.os404.connect.core.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "trusted_devices")
data class TrustedDeviceEntity(
    @PrimaryKey
    val deviceId: String,
    val deviceName: String,
    val deviceType: String,
    val certFingerprint: String,
    val lastIpAddress: String?,
    val lastTcpPort: Int,
    val capabilitiesCsv: String,
    val pairedAtEpochSecs: Long,
    val lastSeenEpochSecs: Long,
    val lastSyncEpochSecs: Long?,
    val revoked: Boolean = false,
    val revokedAtEpochSecs: Long? = null,
    val autoReconnect: Boolean = true
)

@Entity(tableName = "device_history")
data class DeviceHistoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val deviceId: String,
    val deviceName: String,
    val eventType: String,
    val details: String,
    val timestampEpochSecs: Long
)

@Entity(tableName = "sync_events")
data class SyncEventEntity(
    @PrimaryKey
    val eventId: String,
    val sourceDeviceId: String,
    val destinationDeviceId: String,
    val eventType: String,
    val timestampUnix: Long,
    val direction: String,
    val status: String,
    val summary: String,
    val createdAt: Long
)

@Entity(tableName = "clipboard_events")
data class ClipboardEventEntity(
    @PrimaryKey
    val eventId: String,
    val deviceId: String,
    val direction: String,
    val contentHash: String,
    val byteLen: Long,
    val sourceOrigin: String,
    val applied: Boolean,
    val timestampUnix: Long
)

@Entity(tableName = "transfers")
data class TransferEntity(
    @PrimaryKey
    val transferId: String,
    val deviceId: String,
    val direction: String,
    val fileName: String,
    val localUriOrPath: String,
    val fileSize: Long,
    val bytesTransferred: Long,
    val expectedSha256: String,
    val actualSha256: String?,
    val verified: Boolean,
    val state: String,
    val batchId: String?,
    val error: String?,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "notifications",
    primaryKeys = ["deviceId", "notificationId"]
)
data class NotificationEntity(
    val notificationId: String,
    val deviceId: String,
    val appName: String,
    val packageName: String,
    val title: String,
    val bodyPreview: String?,
    val dismissed: Boolean,
    val privacyRedacted: Boolean,
    val postedAt: Long,
    val updatedAt: Long
)

@Entity(tableName = "device_status")
data class DeviceStatusEntity(
    @PrimaryKey
    val deviceId: String,
    val online: Boolean,
    val batteryPercent: Int?,
    val charging: Boolean?,
    val deviceModel: String?,
    val connectionState: String,
    val lastSyncUnix: Long,
    val wifiConnected: Boolean?,
    val signalStrengthDbm: Int?,
    val activePluginsCsv: String,
    val updatedAt: Long
)

@Entity(tableName = "sync_preferences")
data class SyncPreferencesEntity(
    @PrimaryKey
    val deviceId: String,
    val clipboardEnabled: Boolean = true,
    val clipboardMaxBytes: Int = 32768,
    val fileTransferEnabled: Boolean = true,
    val autoAcceptFiles: Boolean = true,
    val notificationsEnabled: Boolean = true,
    val notificationShowBody: Boolean = true,
    val notificationSyncDismiss: Boolean = true,
    val blockedPackagesCsv: String = "",
    val deviceStatusEnabled: Boolean = true,
    val updatedAt: Long = 0L
)

/**
 * Persistent queue for deferred outbound synchronization events created while offline.
 * Sensitive clipboard/notification payloads are excluded prior to insertion.
 */
@Entity(tableName = "offline_sync_queue")
data class OfflineSyncEventEntity(
    @PrimaryKey
    val eventId: String,
    val targetDeviceId: String?,
    val packetType: String,
    val payloadJson: String,
    val createdAtEpochSecs: Long,
    val expiresAtEpochSecs: Long,
    val retryCount: Int = 0
)

/**
 * Shared URL history for Browser Continuity (only populated when link history is enabled).
 */
@Entity(tableName = "shared_links")
data class SharedLinkEntity(
    @PrimaryKey
    val linkId: String,
    val deviceId: String,
    val direction: String,
    val url: String,
    val title: String?,
    val opened: Boolean = false,
    val timestampEpochSecs: Long
)
