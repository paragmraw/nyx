package com.nyx.core.network.di

import com.nyx.core.network.api.CloudApi
import com.nyx.core.network.api.KtorCloudApi
import com.nyx.core.network.app.AppReleaseApi
import com.nyx.core.network.app.AppReleaseDownloader
import com.nyx.core.network.app.KtorAppReleaseApi
import com.nyx.core.network.app.KtorAppReleaseDownloader
import com.nyx.core.network.assistant.AssistantApi
import com.nyx.core.network.assistant.KtorAssistantApi
import com.nyx.core.network.auth.EncryptedSessionStore
import com.nyx.core.network.auth.SessionStore
import com.nyx.core.network.calendar.CalendarSyncApi
import com.nyx.core.network.calendar.KtorCalendarSyncApi
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.util.concurrent.TimeUnit
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import javax.inject.Named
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
  fun provideHttpClient(json: Json): HttpClient = HttpClient(OkHttp) {
    engine {
      config {
        pingInterval(30, TimeUnit.SECONDS)
      }
    }
    install(ContentNegotiation) { json(json) }
    install(HttpTimeout) {
      requestTimeoutMillis = 30_000
      connectTimeoutMillis = 15_000
      socketTimeoutMillis = 30_000
    }
    install(WebSockets)
    expectSuccess = false
  }

  @Provides
  @Singleton
  @Named("download")
  fun provideDownloadHttpClient(): HttpClient = HttpClient(OkHttp) {
    engine {
      config {
        connectTimeout(30, TimeUnit.SECONDS)
        readTimeout(60, TimeUnit.SECONDS)
        // An APK is several megabytes over whatever network the phone happens to be on. The
        // app-wide 30s request timeout would abort a perfectly healthy slow download.
        callTimeout(0, TimeUnit.SECONDS)
        retryOnConnectionFailure(true)
      }
    }
    install(HttpTimeout) {
      requestTimeoutMillis = DOWNLOAD_REQUEST_TIMEOUT_MILLIS
      connectTimeoutMillis = 30_000
      socketTimeoutMillis = 60_000
    }
    expectSuccess = false
  }

  private const val DOWNLOAD_REQUEST_TIMEOUT_MILLIS = 15 * 60 * 1000L

  @Provides
  @Singleton
  @Named("ics")
  fun provideIcsHttpClient(): HttpClient = HttpClient(OkHttp) {
    engine {
      config {
        followRedirects(false)
        followSslRedirects(false)
        connectTimeout(15, TimeUnit.SECONDS)
        readTimeout(30, TimeUnit.SECONDS)
        callTimeout(30, TimeUnit.SECONDS)
      }
    }
    install(HttpTimeout) {
      requestTimeoutMillis = KtorCalendarSyncApi.ICS_TIMEOUT_MILLIS
      connectTimeoutMillis = KtorCalendarSyncApi.ICS_CONNECT_TIMEOUT_MILLIS
      socketTimeoutMillis = KtorCalendarSyncApi.ICS_TIMEOUT_MILLIS
    }
    expectSuccess = false
  }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NetworkBindingsModule {
  @Binds @Singleton abstract fun bindCloudApi(impl: KtorCloudApi): CloudApi
  @Binds @Singleton abstract fun bindAppReleaseApi(impl: KtorAppReleaseApi): AppReleaseApi
  @Binds @Singleton
  abstract fun bindAppReleaseDownloader(impl: KtorAppReleaseDownloader): AppReleaseDownloader
  @Binds @Singleton abstract fun bindSessionStore(impl: EncryptedSessionStore): SessionStore
  @Binds @Singleton abstract fun bindAssistantApi(impl: KtorAssistantApi): AssistantApi
  @Binds @Singleton abstract fun bindCalendarSyncApi(impl: KtorCalendarSyncApi): CalendarSyncApi
}
