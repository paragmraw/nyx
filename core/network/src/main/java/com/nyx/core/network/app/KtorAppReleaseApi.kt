package com.nyx.core.network.app

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.CloudApiException
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class KtorAppReleaseApi @Inject constructor(
  private val client: HttpClient,
  private val config: CloudConfig
) : AppReleaseApi {

  override suspend fun latestRelease(): AppReleaseInfo = withTransientRetry {
    client.get(config.endpoint("/v1/app/latest")).successBody()
  }

  override suspend fun appConfig(): RemoteAppConfig = withTransientRetry {
    client.get(config.endpoint("/v1/app/config")).successBody()
  }

  /**
   * Railway serverless cold starts return 502/503/504 before the container accepts traffic, and
   * an update check that fails on a cold backend would report "no update" for no good reason.
   */
  private suspend fun <T> withTransientRetry(block: suspend () -> T): T {
    val delays = longArrayOf(1_000L, 2_000L, 4_000L)
    var last: Throwable? = null
    for (attempt in 0..delays.size) {
      try {
        return block()
      } catch (error: CloudApiException) {
        if (error.httpStatus !in TRANSIENT_STATUSES || attempt == delays.size) throw error
        last = error
      } catch (error: IOException) {
        if (attempt == delays.size) throw error
        last = error
      }
      delay(delays[attempt])
    }
    throw last ?: IllegalStateException("App release request retry exhausted.")
  }

  private suspend inline fun <reified T> HttpResponse.successBody(): T {
    if (!status.isSuccess()) {
      bodyAsText()
      throw CloudApiException(
        status.value,
        "App release request failed (HTTP ${status.value})."
      )
    }
    return body()
  }

  private companion object {
    val TRANSIENT_STATUSES = setOf(502, 503, 504)
  }
}
