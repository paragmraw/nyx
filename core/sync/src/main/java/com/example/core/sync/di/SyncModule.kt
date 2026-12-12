package com.example.core.sync.di

import com.example.core.sync.AndroidNetworkMonitor
import com.example.core.sync.NetworkMonitor
import com.example.core.sync.SyncLocalStore
import com.example.core.sync.store.RoomSyncStore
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
