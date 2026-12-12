package com.nyx.di

import com.nyx.BuildConfig
import com.nyx.core.network.CloudConfig
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CloudConfigurationModule {
  @Provides
  @Singleton
  fun provideCloudConfig(): CloudConfig = CloudConfig(
    apiBaseUrl = BuildConfig.API_BASE_URL,
    googleWebClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID
  )
}
