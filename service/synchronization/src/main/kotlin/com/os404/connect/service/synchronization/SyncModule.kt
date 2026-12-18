package com.os404.connect.service.synchronization

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {

    @Binds
    @Singleton
    abstract fun bindSyncStorage(impl: RoomSyncStorage): SyncStorage

    @Binds
    @Singleton
    abstract fun bindLocalSyncPlatform(impl: AndroidSyncPlatform): LocalSyncPlatform
}
