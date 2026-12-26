package com.nyx.di

import com.nyx.assistant.HermesAssistantRepositoryImpl
import com.nyx.core.domain.repository.HermesAssistantRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AssistantModule {
  @Binds
  @Singleton
  abstract fun bindHermesAssistantRepository(
    impl: HermesAssistantRepositoryImpl
  ): HermesAssistantRepository
}
