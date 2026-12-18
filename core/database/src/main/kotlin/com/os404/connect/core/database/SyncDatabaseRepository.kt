package com.os404.connect.core.database

import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SyncDatabaseRepository @Inject constructor(
    private val syncEventDao: SyncEventDao,
    private val clipboardEventDao: ClipboardEventDao,
    private val transferDao: TransferDao,
    private val notificationDao: NotificationDao,
    private val deviceStatusDao: DeviceStatusDao,
    private val syncPreferencesDao: SyncPreferencesDao,
    private val offlineSyncEventDao: OfflineSyncEventDao,
    private val sharedLinkDao: SharedLinkDao
) {
    fun observeSyncEvents(limit: Int = 100): Flow<List<SyncEventEntity>> =
        syncEventDao.observeRecent(limit)

    fun observeClipboardEvents(limit: Int = 50): Flow<List<ClipboardEventEntity>> =
        clipboardEventDao.observeRecent(limit)

    fun observeTransfers(limit: Int = 100): Flow<List<TransferEntity>> =
        transferDao.observeRecent(limit)

    fun observeNotifications(limit: Int = 100): Flow<List<NotificationEntity>> =
        notificationDao.observeRecent(limit)

    fun observeDeviceStatuses(): Flow<List<DeviceStatusEntity>> =
        deviceStatusDao.observeAll()

    fun observeDevicePreferences(): Flow<List<SyncPreferencesEntity>> =
        syncPreferencesDao.observeAll()

    fun observeOfflineQueueCount(): Flow<Int> =
        offlineSyncEventDao.observePendingCount(System.currentTimeMillis() / 1000L)

    fun observeSharedLinks(limit: Int = 50): Flow<List<SharedLinkEntity>> =
        sharedLinkDao.observeRecent(limit)

    suspend fun hasSyncEvent(eventId: String): Boolean = syncEventDao.exists(eventId)

    suspend fun recordSyncEvent(entry: SyncEventEntity) = syncEventDao.upsert(entry)

    suspend fun recordClipboardEvent(entry: ClipboardEventEntity) = clipboardEventDao.upsert(entry)

    suspend fun clearClipboardHistory() = clipboardEventDao.clearAll()

    suspend fun upsertTransfer(entry: TransferEntity) = transferDao.upsert(entry)

    suspend fun getTransfer(transferId: String): TransferEntity? = transferDao.getById(transferId)

    suspend fun updateTransferProgress(
        transferId: String,
        bytes: Long,
        state: String,
        error: String? = null
    ) = transferDao.updateProgress(
        transferId = transferId,
        bytes = bytes,
        state = state,
        error = error,
        updatedAt = System.currentTimeMillis() / 1000L
    )

    suspend fun completeTransfer(
        transferId: String,
        bytes: Long,
        path: String,
        sha256: String?,
        verified: Boolean,
        state: String,
        error: String? = null
    ) = transferDao.complete(
        transferId = transferId,
        bytes = bytes,
        path = path,
        sha = sha256,
        verified = verified,
        state = state,
        error = error,
        updatedAt = System.currentTimeMillis() / 1000L
    )

    suspend fun upsertNotification(entry: NotificationEntity) = notificationDao.upsert(entry)

    suspend fun markNotificationDismissed(deviceId: String, notificationId: String) =
        notificationDao.markDismissed(deviceId, notificationId, System.currentTimeMillis() / 1000L)

    suspend fun upsertDeviceStatus(entry: DeviceStatusEntity) = deviceStatusDao.upsert(entry)

    suspend fun getPreferences(deviceId: String): SyncPreferencesEntity =
        syncPreferencesDao.getById(deviceId) ?: SyncPreferencesEntity(deviceId = deviceId)

    suspend fun savePreferences(entry: SyncPreferencesEntity) = syncPreferencesDao.upsert(entry)

    suspend fun enqueueOfflineEvent(entry: OfflineSyncEventEntity) =
        offlineSyncEventDao.enqueue(entry)

    suspend fun listPendingOfflineEvents(nowSecs: Long = System.currentTimeMillis() / 1000L): List<OfflineSyncEventEntity> {
        offlineSyncEventDao.pruneExpired(nowSecs)
        return offlineSyncEventDao.listPending(nowSecs)
    }

    suspend fun removeOfflineEvent(eventId: String) = offlineSyncEventDao.deleteById(eventId)

    suspend fun incrementOfflineRetry(eventId: String) = offlineSyncEventDao.incrementRetry(eventId)

    suspend fun upsertSharedLink(entry: SharedLinkEntity) = sharedLinkDao.upsert(entry)

    suspend fun markSharedLinkOpened(linkId: String) = sharedLinkDao.markOpened(linkId)

    suspend fun clearSharedLinks() = sharedLinkDao.clearAll()
}
