package com.os404.connect.core.database

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideConnectDatabase(
        @ApplicationContext context: Context
    ): ConnectDatabase {
        return Room.databaseBuilder(
            context,
            ConnectDatabase::class.java,
            "404connect_trust.db"
        )
            .addMigrations(
                ConnectDatabase.MIGRATION_1_2,
                ConnectDatabase.MIGRATION_2_3
            )
            .build()
    }

    @Provides
    fun provideTrustedDeviceDao(db: ConnectDatabase): TrustedDeviceDao = db.trustedDeviceDao()

    @Provides
    fun provideDeviceHistoryDao(db: ConnectDatabase): DeviceHistoryDao = db.deviceHistoryDao()

    @Provides
    fun provideSyncEventDao(db: ConnectDatabase): SyncEventDao = db.syncEventDao()

    @Provides
    fun provideClipboardEventDao(db: ConnectDatabase): ClipboardEventDao = db.clipboardEventDao()

    @Provides
    fun provideTransferDao(db: ConnectDatabase): TransferDao = db.transferDao()

    @Provides
    fun provideNotificationDao(db: ConnectDatabase): NotificationDao = db.notificationDao()

    @Provides
    fun provideDeviceStatusDao(db: ConnectDatabase): DeviceStatusDao = db.deviceStatusDao()

    @Provides
    fun provideSyncPreferencesDao(db: ConnectDatabase): SyncPreferencesDao = db.syncPreferencesDao()

    @Provides
    fun provideOfflineSyncEventDao(db: ConnectDatabase): OfflineSyncEventDao = db.offlineSyncEventDao()

    @Provides
    fun provideSharedLinkDao(db: ConnectDatabase): SharedLinkDao = db.sharedLinkDao()
}
