package com.os404.connect.core.database

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Dao
interface TrustedDeviceDao {
    @Query("SELECT * FROM trusted_devices WHERE revoked = 0 ORDER BY lastSeenEpochSecs DESC")
    fun observeTrusted(): Flow<List<TrustedDeviceEntity>>

    @Query("SELECT * FROM trusted_devices ORDER BY lastSeenEpochSecs DESC")
    fun observeAll(): Flow<List<TrustedDeviceEntity>>

    @Query("SELECT * FROM trusted_devices WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getById(deviceId: String): TrustedDeviceEntity?

    @Query("SELECT * FROM trusted_devices WHERE revoked = 0")
    suspend fun listTrusted(): List<TrustedDeviceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(device: TrustedDeviceEntity)

    @Query(
        "UPDATE trusted_devices SET lastSeenEpochSecs = :lastSeen, " +
            "lastIpAddress = COALESCE(:lastIp, lastIpAddress), " +
            "lastTcpPort = CASE WHEN :lastPort > 0 THEN :lastPort ELSE lastTcpPort END " +
            "WHERE deviceId = :deviceId AND revoked = 0"
    )
    suspend fun updateLastSeen(deviceId: String, lastSeen: Long, lastIp: String?, lastPort: Int)

    @Query("UPDATE trusted_devices SET lastSyncEpochSecs = :lastSync WHERE deviceId = :deviceId")
    suspend fun updateLastSync(deviceId: String, lastSync: Long)

    @Query("UPDATE trusted_devices SET deviceName = :newName WHERE deviceId = :deviceId")
    suspend fun renameDevice(deviceId: String, newName: String)

    @Query("UPDATE trusted_devices SET autoReconnect = :enabled WHERE deviceId = :deviceId")
    suspend fun setAutoReconnect(deviceId: String, enabled: Boolean)

    @Query("UPDATE trusted_devices SET revoked = 1, revokedAtEpochSecs = :revokedAt WHERE deviceId = :deviceId")
    suspend fun revoke(deviceId: String, revokedAt: Long): Int

    @Query("DELETE FROM trusted_devices WHERE deviceId = :deviceId")
    suspend fun deleteById(deviceId: String): Int
}

@Dao
interface DeviceHistoryDao {
    @Query("SELECT * FROM device_history ORDER BY timestampEpochSecs DESC, id DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<DeviceHistoryEntity>>

    @Insert
    suspend fun insert(entry: DeviceHistoryEntity)

    @Query("DELETE FROM device_history WHERE deviceId = :deviceId")
    suspend fun deleteForDevice(deviceId: String)
}

@Dao
interface SyncEventDao {
    @Query("SELECT EXISTS(SELECT 1 FROM sync_events WHERE eventId = :eventId)")
    suspend fun exists(eventId: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SyncEventEntity)

    @Query("SELECT * FROM sync_events ORDER BY createdAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<SyncEventEntity>>
}

@Dao
interface ClipboardEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: ClipboardEventEntity)

    @Query("SELECT * FROM clipboard_events ORDER BY timestampUnix DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<ClipboardEventEntity>>

    @Query("DELETE FROM clipboard_events")
    suspend fun clearAll()
}

@Dao
interface TransferDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: TransferEntity)

    @Query("SELECT * FROM transfers WHERE transferId = :transferId LIMIT 1")
    suspend fun getById(transferId: String): TransferEntity?

    @Query("UPDATE transfers SET bytesTransferred = :bytes, state = :state, error = :error, updatedAt = :updatedAt WHERE transferId = :transferId")
    suspend fun updateProgress(transferId: String, bytes: Long, state: String, error: String?, updatedAt: Long)

    @Query("UPDATE transfers SET bytesTransferred = :bytes, localUriOrPath = :path, actualSha256 = :sha, verified = :verified, state = :state, error = :error, updatedAt = :updatedAt WHERE transferId = :transferId")
    suspend fun complete(transferId: String, bytes: Long, path: String, sha: String?, verified: Boolean, state: String, error: String?, updatedAt: Long)

    @Query("SELECT * FROM transfers ORDER BY updatedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<TransferEntity>>
}

@Dao
interface NotificationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: NotificationEntity)

    @Query("UPDATE notifications SET dismissed = 1, updatedAt = :updatedAt WHERE deviceId = :deviceId AND notificationId = :notificationId")
    suspend fun markDismissed(deviceId: String, notificationId: String, updatedAt: Long)

    @Query("SELECT * FROM notifications ORDER BY updatedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<NotificationEntity>>
}

@Dao
interface DeviceStatusDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: DeviceStatusEntity)

    @Query("SELECT * FROM device_status WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getById(deviceId: String): DeviceStatusEntity?

    @Query("SELECT * FROM device_status ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<DeviceStatusEntity>>
}

@Dao
interface SyncPreferencesDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SyncPreferencesEntity)

    @Query("SELECT * FROM sync_preferences WHERE deviceId = :deviceId LIMIT 1")
    suspend fun getById(deviceId: String): SyncPreferencesEntity?

    @Query("SELECT * FROM sync_preferences")
    fun observeAll(): Flow<List<SyncPreferencesEntity>>
}

@Dao
interface OfflineSyncEventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun enqueue(entry: OfflineSyncEventEntity)

    @Query("SELECT * FROM offline_sync_queue WHERE expiresAtEpochSecs > :nowSecs ORDER BY createdAtEpochSecs ASC")
    suspend fun listPending(nowSecs: Long): List<OfflineSyncEventEntity>

    @Query("SELECT COUNT(*) FROM offline_sync_queue WHERE expiresAtEpochSecs > :nowSecs")
    fun observePendingCount(nowSecs: Long): Flow<Int>

    @Query("DELETE FROM offline_sync_queue WHERE eventId = :eventId")
    suspend fun deleteById(eventId: String)

    @Query("UPDATE offline_sync_queue SET retryCount = retryCount + 1 WHERE eventId = :eventId")
    suspend fun incrementRetry(eventId: String)

    @Query("DELETE FROM offline_sync_queue WHERE expiresAtEpochSecs <= :nowSecs")
    suspend fun pruneExpired(nowSecs: Long)
}

@Dao
interface SharedLinkDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: SharedLinkEntity)

    @Query("SELECT * FROM shared_links ORDER BY timestampEpochSecs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 50): Flow<List<SharedLinkEntity>>

    @Query("UPDATE shared_links SET opened = 1 WHERE linkId = :linkId")
    suspend fun markOpened(linkId: String)

    @Query("DELETE FROM shared_links")
    suspend fun clearAll()
}

@Database(
    entities = [
        TrustedDeviceEntity::class,
        DeviceHistoryEntity::class,
        SyncEventEntity::class,
        ClipboardEventEntity::class,
        TransferEntity::class,
        NotificationEntity::class,
        DeviceStatusEntity::class,
        SyncPreferencesEntity::class,
        OfflineSyncEventEntity::class,
        SharedLinkEntity::class
    ],
    version = 3,
    exportSchema = false
)
abstract class ConnectDatabase : RoomDatabase() {
    abstract fun trustedDeviceDao(): TrustedDeviceDao
    abstract fun deviceHistoryDao(): DeviceHistoryDao
    abstract fun syncEventDao(): SyncEventDao
    abstract fun clipboardEventDao(): ClipboardEventDao
    abstract fun transferDao(): TransferDao
    abstract fun notificationDao(): NotificationDao
    abstract fun deviceStatusDao(): DeviceStatusDao
    abstract fun syncPreferencesDao(): SyncPreferencesDao
    abstract fun offlineSyncEventDao(): OfflineSyncEventDao
    abstract fun sharedLinkDao(): SharedLinkDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_events` (
                        `eventId` TEXT NOT NULL,
                        `sourceDeviceId` TEXT NOT NULL,
                        `destinationDeviceId` TEXT NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `timestampUnix` INTEGER NOT NULL,
                        `direction` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`eventId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clipboard_events` (
                        `eventId` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `contentHash` TEXT NOT NULL,
                        `byteLen` INTEGER NOT NULL,
                        `sourceOrigin` TEXT NOT NULL,
                        `applied` INTEGER NOT NULL,
                        `timestampUnix` INTEGER NOT NULL,
                        PRIMARY KEY(`eventId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `transfers` (
                        `transferId` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `fileName` TEXT NOT NULL,
                        `localUriOrPath` TEXT NOT NULL,
                        `fileSize` INTEGER NOT NULL,
                        `bytesTransferred` INTEGER NOT NULL,
                        `expectedSha256` TEXT NOT NULL,
                        `actualSha256` TEXT,
                        `verified` INTEGER NOT NULL,
                        `state` TEXT NOT NULL,
                        `batchId` TEXT,
                        `error` TEXT,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`transferId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `notifications` (
                        `notificationId` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `bodyPreview` TEXT,
                        `dismissed` INTEGER NOT NULL,
                        `privacyRedacted` INTEGER NOT NULL,
                        `postedAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceId`, `notificationId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `device_status` (
                        `deviceId` TEXT NOT NULL,
                        `online` INTEGER NOT NULL,
                        `batteryPercent` INTEGER,
                        `charging` INTEGER,
                        `deviceModel` TEXT,
                        `connectionState` TEXT NOT NULL,
                        `lastSyncUnix` INTEGER NOT NULL,
                        `wifiConnected` INTEGER,
                        `signalStrengthDbm` INTEGER,
                        `activePluginsCsv` TEXT NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `sync_preferences` (
                        `deviceId` TEXT NOT NULL,
                        `clipboardEnabled` INTEGER NOT NULL,
                        `clipboardMaxBytes` INTEGER NOT NULL,
                        `fileTransferEnabled` INTEGER NOT NULL,
                        `autoAcceptFiles` INTEGER NOT NULL,
                        `notificationsEnabled` INTEGER NOT NULL,
                        `notificationShowBody` INTEGER NOT NULL,
                        `notificationSyncDismiss` INTEGER NOT NULL,
                        `blockedPackagesCsv` TEXT NOT NULL,
                        `deviceStatusEnabled` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`deviceId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `offline_sync_queue` (
                        `eventId` TEXT NOT NULL,
                        `targetDeviceId` TEXT,
                        `packetType` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `createdAtEpochSecs` INTEGER NOT NULL,
                        `expiresAtEpochSecs` INTEGER NOT NULL,
                        `retryCount` INTEGER NOT NULL,
                        PRIMARY KEY(`eventId`)
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `shared_links` (
                        `linkId` TEXT NOT NULL,
                        `deviceId` TEXT NOT NULL,
                        `direction` TEXT NOT NULL,
                        `url` TEXT NOT NULL,
                        `title` TEXT,
                        `opened` INTEGER NOT NULL,
                        `timestampEpochSecs` INTEGER NOT NULL,
                        PRIMARY KEY(`linkId`)
                    )
                    """.trimIndent()
                )
            }
        }
    }
}
