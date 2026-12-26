package com.nyx.core.network.di

import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.KtorCloudApi
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.EncryptedOllamaCredentialsStore
import com.nyx.core.network.assistant.KtorAssistantApi
import com.nyx.core.network.assistant.OllamaCredentialsStore
import com.nyx.core.network.auth.EncryptedSessionStore
import com.nyx.core.network.auth.SessionStore
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
  @Provides
  @Singleton
  fun provideJson(): Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }

  @Provides
  @Singleton
  fun provideHttpClient(json: Json): HttpClient = HttpClient(CIO) {
    install(ContentNegotiation) { json(json) }
    install(HttpTimeout) {
      requestTimeoutMillis = 30_000
      connectTimeoutMillis = 15_000
      socketTimeoutMillis = 30_000
    }
    install(WebSockets) { pingIntervalMillis = 30_000 }
    expectSuccess = false
  }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NetworkBindingsModule {
  @Binds @Singleton abstract fun bindCloudApi(impl: KtorCloudApi): CloudApi
  @Binds @Singleton abstract fun bindSessionStore(impl: EncryptedSessionStore): SessionStore
  @Binds @Singleton abstract fun bindAssistantApi(impl: KtorAssistantApi): AssistantApi
  @Binds @Singleton abstract fun bindOllamaCredentialsStore(
    impl: EncryptedOllamaCredentialsStore
  ): OllamaCredentialsStore
}
