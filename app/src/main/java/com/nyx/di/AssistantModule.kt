package com.nyx.di

import com.nyx.assistant.NyxAiRepositoryImpl
import com.nyx.core.domain.repository.NyxAiRepository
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
  abstract fun bindNyxAiRepository(
    impl: NyxAiRepositoryImpl
  ): NyxAiRepository
}
