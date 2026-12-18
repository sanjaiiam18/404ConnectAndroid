package com.os404.connect.service.synchronization

import com.os404.connect.core.database.AppPreferencesRepository
import com.os404.connect.core.database.ClipboardEventEntity
import com.os404.connect.core.database.DeviceStatusEntity
import com.os404.connect.core.database.NotificationEntity
import com.os404.connect.core.database.OfflineSyncEventEntity
import com.os404.connect.core.database.SharedLinkEntity
import com.os404.connect.core.database.SyncDatabaseRepository
import com.os404.connect.core.database.SyncEventEntity
import com.os404.connect.core.database.SyncPreferencesEntity
import com.os404.connect.core.database.TransferEntity
import com.os404.connect.core.database.UserPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import javax.inject.Inject
import javax.inject.Singleton

interface SyncStorage {
    val userPreferences: Flow<UserPreferences>
    fun observeSyncEvents(limit: Int = 100): Flow<List<SyncEventEntity>>
    fun observeClipboardEvents(limit: Int = 50): Flow<List<ClipboardEventEntity>>
    fun observeTransfers(limit: Int = 100): Flow<List<TransferEntity>>
    fun observeNotifications(limit: Int = 100): Flow<List<NotificationEntity>>
    fun observeDeviceStatuses(): Flow<List<DeviceStatusEntity>>
    fun observeOfflineQueueCount(): Flow<Int> = flowOf(0)
    fun observeSharedLinks(limit: Int = 50): Flow<List<SharedLinkEntity>> = flowOf(emptyList())

    suspend fun currentUserPreferences(): UserPreferences
    suspend fun getDevicePreferences(deviceId: String): SyncPreferencesEntity
    suspend fun saveDevicePreferences(prefs: SyncPreferencesEntity)

    suspend fun hasSyncEvent(eventId: String): Boolean
    suspend fun recordSyncEvent(entry: SyncEventEntity)
    suspend fun recordClipboardEvent(entry: ClipboardEventEntity)
    suspend fun clearClipboardHistory() {}
    suspend fun upsertTransfer(entry: TransferEntity)
    suspend fun getTransfer(transferId: String): TransferEntity?
    suspend fun updateTransferProgress(transferId: String, bytes: Long, state: String, error: String? = null)
    suspend fun completeTransfer(
        transferId: String,
        bytes: Long,
        path: String,
        sha256: String?,
        verified: Boolean,
        state: String,
        error: String? = null
    )
    suspend fun upsertNotification(entry: NotificationEntity)
    suspend fun markNotificationDismissed(deviceId: String, notificationId: String)
    suspend fun upsertDeviceStatus(entry: DeviceStatusEntity)

    suspend fun enqueueOfflineEvent(entry: OfflineSyncEventEntity) {}
    suspend fun listPendingOfflineEvents(nowSecs: Long = System.currentTimeMillis() / 1000L): List<OfflineSyncEventEntity> = emptyList()
    suspend fun removeOfflineEvent(eventId: String) {}
    suspend fun incrementOfflineRetry(eventId: String) {}

    suspend fun upsertSharedLink(entry: SharedLinkEntity) {}
    suspend fun markSharedLinkOpened(linkId: String) {}
    suspend fun clearSharedLinks() {}
}

@Singleton
class RoomSyncStorage @Inject constructor(
    private val dbRepo: SyncDatabaseRepository,
    private val prefsRepo: AppPreferencesRepository
) : SyncStorage {
    override val userPreferences: Flow<UserPreferences> = prefsRepo.preferences

    override fun observeSyncEvents(limit: Int): Flow<List<SyncEventEntity>> = dbRepo.observeSyncEvents(limit)
    override fun observeClipboardEvents(limit: Int): Flow<List<ClipboardEventEntity>> = dbRepo.observeClipboardEvents(limit)
    override fun observeTransfers(limit: Int): Flow<List<TransferEntity>> = dbRepo.observeTransfers(limit)
    override fun observeNotifications(limit: Int): Flow<List<NotificationEntity>> = dbRepo.observeNotifications(limit)
    override fun observeDeviceStatuses(): Flow<List<DeviceStatusEntity>> = dbRepo.observeDeviceStatuses()
    override fun observeOfflineQueueCount(): Flow<Int> = dbRepo.observeOfflineQueueCount()
    override fun observeSharedLinks(limit: Int): Flow<List<SharedLinkEntity>> = dbRepo.observeSharedLinks(limit)

    override suspend fun currentUserPreferences(): UserPreferences = prefsRepo.preferences.first()
    override suspend fun getDevicePreferences(deviceId: String): SyncPreferencesEntity = dbRepo.getPreferences(deviceId)
    override suspend fun saveDevicePreferences(prefs: SyncPreferencesEntity) = dbRepo.savePreferences(prefs)

    override suspend fun hasSyncEvent(eventId: String): Boolean = dbRepo.hasSyncEvent(eventId)
    override suspend fun recordSyncEvent(entry: SyncEventEntity) = dbRepo.recordSyncEvent(entry)
    override suspend fun recordClipboardEvent(entry: ClipboardEventEntity) = dbRepo.recordClipboardEvent(entry)
    override suspend fun clearClipboardHistory() = dbRepo.clearClipboardHistory()
    override suspend fun upsertTransfer(entry: TransferEntity) = dbRepo.upsertTransfer(entry)
    override suspend fun getTransfer(transferId: String): TransferEntity? = dbRepo.getTransfer(transferId)
    override suspend fun updateTransferProgress(transferId: String, bytes: Long, state: String, error: String?) =
        dbRepo.updateTransferProgress(transferId, bytes, state, error)
    override suspend fun completeTransfer(
        transferId: String,
        bytes: Long,
        path: String,
        sha256: String?,
        verified: Boolean,
        state: String,
        error: String?
    ) = dbRepo.completeTransfer(transferId, bytes, path, sha256, verified, state, error)

    override suspend fun upsertNotification(entry: NotificationEntity) = dbRepo.upsertNotification(entry)
    override suspend fun markNotificationDismissed(deviceId: String, notificationId: String) =
        dbRepo.markNotificationDismissed(deviceId, notificationId)
    override suspend fun upsertDeviceStatus(entry: DeviceStatusEntity) = dbRepo.upsertDeviceStatus(entry)

    override suspend fun enqueueOfflineEvent(entry: OfflineSyncEventEntity) = dbRepo.enqueueOfflineEvent(entry)
    override suspend fun listPendingOfflineEvents(nowSecs: Long): List<OfflineSyncEventEntity> =
        dbRepo.listPendingOfflineEvents(nowSecs)
    override suspend fun removeOfflineEvent(eventId: String) = dbRepo.removeOfflineEvent(eventId)
    override suspend fun incrementOfflineRetry(eventId: String) = dbRepo.incrementOfflineRetry(eventId)

    override suspend fun upsertSharedLink(entry: SharedLinkEntity) = dbRepo.upsertSharedLink(entry)
    override suspend fun markSharedLinkOpened(linkId: String) = dbRepo.markSharedLinkOpened(linkId)
    override suspend fun clearSharedLinks() = dbRepo.clearSharedLinks()
}
