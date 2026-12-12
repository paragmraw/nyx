package com.example.core.network.realtime

import com.example.core.network.CloudConfig
import com.example.core.network.api.RealtimeSyncEvent
import com.example.core.network.auth.AccessTokenCoordinator
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.consumeEach
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Authenticated payload-free invalidation stream. Reconnection policy lives in core:sync. */
@Singleton
class DaycraftRealtimeClient @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator,
  private val json: Json
) {
  suspend fun listen(onSyncInvalidated: suspend (RealtimeSyncEvent) -> Unit) {
    val accessToken = tokens.validAccessToken()
    val endpoint = config.endpoint("/v1/ws").replaceFirst(Regex("^http"), "ws")
    try {
      client.webSocket(
        urlString = endpoint,
        request = { header(HttpHeaders.Authorization, "Bearer $accessToken") }
      ) {
        incoming.consumeEach { frame ->
          if (frame !is Frame.Text) return@consumeEach
          val event = runCatching { json.decodeFromString<RealtimeSyncEvent>(frame.readText()) }
            .getOrNull() ?: return@consumeEach
          if (event.type == "sync") onSyncInvalidated(event)
        }
      }
    } catch (error: ClientRequestException) {
      if (error.response.status == HttpStatusCode.Unauthorized) {
        tokens.afterUnauthorized(accessToken)
      }
      throw error
    } catch (cancelled: CancellationException) {
      throw cancelled
    }
  }
}
