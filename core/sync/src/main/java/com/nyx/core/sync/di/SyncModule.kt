package com.nyx.core.sync.di

import com.nyx.core.sync.AndroidNetworkMonitor
import com.nyx.core.sync.NetworkMonitor
import com.nyx.core.sync.SyncLocalStore
import com.nyx.core.sync.store.RoomSyncStore
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncModule {
  @Binds @Singleton abstract fun bindSyncLocalStore(impl: RoomSyncStore): SyncLocalStore
  @Binds @Singleton abstract fun bindNetworkMonitor(impl: AndroidNetworkMonitor): NetworkMonitor
}
