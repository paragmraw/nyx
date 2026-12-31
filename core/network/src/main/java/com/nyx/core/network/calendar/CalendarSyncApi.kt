package com.nyx.core.network.calendar

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.CloudApiException
import com.nyx.core.network.api.SessionExpiredException
import com.nyx.core.network.auth.AccessTokenCoordinator
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

@Serializable
data class CalendarAccountSyncDto(
  val id: String,
  val providerType: String,
  val displayName: String,
  val accountIdentifier: String,
  val accountEmail: String? = null,
  val colorHex: String = "#6366F1",
  val isPrimary: Boolean = false,
  val isEnabled: Boolean = true,
  val isTwoWaySync: Boolean = true,
  val lastSyncedMillis: Long? = null,
  val externalCalendarId: String? = null,
  val syncStatusMessage: String? = null
)

@Serializable
data class CalendarEventSyncDto(
  val id: String,
  val accountId: String,
  val externalEventId: String,
  val title: String,
  val description: String = "",
  val location: String = "",
  val startMillis: Long,
  val endMillis: Long,
  val isAllDay: Boolean = false,
  val colorHex: String = "#6366F1",
  val isReadOnly: Boolean = false,
  val iCalUid: String? = null,
  val organizerEmail: String? = null,
  val attendeeCount: Int = 0,
  val conferenceUrl: String? = null,
  val category: String = "PERSONAL_EVENT",
  val responseStatus: String = "NONE",
  val availability: String = "BUSY",
  val isActionableCandidate: Boolean = false,
  val linkedTaskId: String? = null,
  val dedupGroupId: String? = null,
  val isDuplicateSuppressed: Boolean = false,
  val updatedAtMillis: Long = 0L
)

@Serializable
data class CalendarSyncPushRequestDto(
  val accounts: List<CalendarAccountSyncDto> = emptyList(),
  val events: List<CalendarEventSyncDto> = emptyList(),
  val removeAccountIds: List<String> = emptyList(),
  val syncedAtMillis: Long = System.currentTimeMillis()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CalendarSyncPushResponseDto(
  @JsonNames("accountCount")
  val acceptedAccounts: Int = 0,
  @JsonNames("eventCount")
  val acceptedEvents: Int = 0,
  val syncedAtMillis: Long = 0L,
  val mergedEventCount: Int = 0,
  val duplicatesCancelled: Int = 0,
  val conflictsCount: Int = 0
)

@Serializable
data class CalendarSyncStatusDto(
  val accountCount: Int = 0,
  val eventCount: Int = 0,
  val lastSyncedAtMillis: Long? = null,
  val providerCounts: Map<String, Int> = emptyMap()
)

interface CalendarSyncApi {
  suspend fun pushSync(request: CalendarSyncPushRequestDto): CalendarSyncPushResponseDto
  suspend fun status(): CalendarSyncStatusDto
  suspend fun fetchIcsFeed(url: String): Result<String>
}

@Singleton
class KtorCalendarSyncApi @Inject constructor(
  private val client: HttpClient,
  @Named("ics") private val icsClient: HttpClient,
  private val config: CloudConfig,
  private val tokens: AccessTokenCoordinator
) : CalendarSyncApi {

  override suspend fun pushSync(request: CalendarSyncPushRequestDto): CalendarSyncPushResponseDto =
    authorizedResponse(retryTransient = true) { token ->
      client.post(config.endpoint("/v1/calendars/sync/push")) {
        header(HttpHeaders.Authorization, "Bearer $token")
        contentType(ContentType.Application.Json)
        setBody(request)
      }
    }.successBody()

  override suspend fun status(): CalendarSyncStatusDto = authorizedResponse { token ->
    client.get(config.endpoint("/v1/calendars/status")) {
      header(HttpHeaders.Authorization, "Bearer $token")
    }
  }.successBody()

  override suspend fun fetchIcsFeed(url: String): Result<String> {
    try {
      var currentUri = parseAndValidateHttpsUri(url)
      var redirects = 0
      var transientRetries = 0
      while (true) {
        val outcome = try {
          val response = icsClient.get(currentUri.toString()) {
            header(HttpHeaders.Accept, "text/calendar, text/plain;q=0.8, */*;q=0.1")
            timeout {
              requestTimeoutMillis = ICS_TIMEOUT_MILLIS
              connectTimeoutMillis = ICS_CONNECT_TIMEOUT_MILLIS
              socketTimeoutMillis = ICS_TIMEOUT_MILLIS
            }
          }
          if (response.status.value in REDIRECT_STATUSES) {
            val location = response.headers[HttpHeaders.Location]?.trim()
            discardBody(response)
            if (location == null) {
              throw IllegalArgumentException("ICS feed redirect missing Location header.")
            }
            if (redirects >= MAX_REDIRECTS) {
              throw IllegalArgumentException("ICS feed exceeded maximum redirect limit ($MAX_REDIRECTS).")
            }
            val resolvedUri = currentUri.resolve(location)
            if (!resolvedUri.scheme.equals("https", ignoreCase = true) || resolvedUri.host.isNullOrBlank()) {
              throw SecurityException("ICS feed redirected to a non-HTTPS URL and was blocked.")
            }
            currentUri = resolvedUri
            redirects++
            null
          } else if (response.status.value in ICS_TRANSIENT_STATUSES) {
            discardBody(response)
            if (transientRetries < ICS_RETRY_DELAYS.size) {
              delay(ICS_RETRY_DELAYS[transientRetries])
              transientRetries++
              null
            } else {
              throw CloudApiException(response.status.value, "Failed to fetch ICS feed (HTTP ${response.status.value}).")
            }
          } else if (!response.status.isSuccess()) {
            discardBody(response)
            throw when (response.status.value) {
              401, 403 -> CloudApiException(
                response.status.value,
                "Access denied (HTTP ${response.status.value}) — calendar link may require organization sign-in or expired token."
              )
              404 -> CloudApiException(
                404,
                "Calendar feed not found (HTTP 404). Check the ICS link."
              )
              else -> CloudApiException(
                response.status.value,
                "Failed to fetch ICS feed (HTTP ${response.status.value})."
              )
            }
          } else {
            val contentType = response.headers[HttpHeaders.ContentType]
            if (contentType?.contains("text/html", ignoreCase = true) == true) {
              discardBody(response)
              throw IllegalStateException(NON_ICS_PAGE_MESSAGE)
            }
            val declaredLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
            if (declaredLength != null && declaredLength > MAX_ICS_BYTES) {
              throw IllegalStateException("ICS feed exceeds maximum allowed size of 2 MB.")
            }
            val payload = readBodyWithCap(response, MAX_ICS_BYTES)
            if (!payload.contains(VCALENDAR_MARKER, ignoreCase = true)) {
              throw IllegalStateException(NON_ICS_PAGE_MESSAGE)
            }
            payload
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (io: IOException) {
          if (transientRetries < ICS_RETRY_DELAYS.size) {
            delay(ICS_RETRY_DELAYS[transientRetries])
            transientRetries++
            null
          } else {
            throw io
          }
        }
        if (outcome != null) {
          return Result.success(outcome)
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Throwable) {
      return Result.failure(error)
    }
  }

  private suspend fun discardBody(response: HttpResponse) {
    try {
      response.bodyAsText()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Throwable) {
      // Best-effort drain so connection can be reused before retry or redirect.
    }
  }

  private suspend fun readBodyWithCap(response: HttpResponse, maxBytes: Int): String {
    val channel = response.bodyAsChannel()
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var totalRead = 0
    while (!channel.isClosedForRead) {
      val read = channel.readAvailable(buffer, 0, buffer.size)
      if (read <= 0) break
      totalRead += read
      if (totalRead > maxBytes) {
        throw IllegalStateException("ICS feed exceeds maximum allowed size of 2 MB.")
      }
      out.write(buffer, 0, read)
    }
    return out.toString(Charsets.UTF_8.name())
  }

  private fun parseAndValidateHttpsUri(rawUrl: String): URI {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) {
      throw IllegalArgumentException("ICS feed URL must not be blank.")
    }
    val uri = runCatching { URI(trimmed) }.getOrElse {
      throw IllegalArgumentException("ICS feed URL is invalid.")
    }
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank()) {
      throw IllegalArgumentException("ICS feed URL must use https:// with a valid host.")
    }
    return uri
  }

  private suspend fun authorizedResponse(
    retryTransient: Boolean = true,
    request: suspend (accessToken: String) -> HttpResponse
  ): HttpResponse {
    var token = tokens.validAccessToken()
    var refreshedAfter401 = false
    var transientRetries = 0
    while (true) {
      val response = request(token)
      if (response.status == HttpStatusCode.Unauthorized) {
        response.bodyAsText()
        if (refreshedAfter401) {
          tokens.invalidateSession()
          throw SessionExpiredException()
        }
        token = tokens.afterUnauthorized(token)
        refreshedAfter401 = true
        continue
      }
      if (retryTransient && response.status.value in TRANSIENT_STATUSES && transientRetries < 2) {
        response.bodyAsText()
        delay(1_000L shl transientRetries)
        transientRetries += 1
        token = tokens.validAccessToken()
        continue
      }
      return response
    }
  }

  private suspend inline fun <reified T> HttpResponse.successBody(): T {
    if (!status.isSuccess()) {
      throw toCalendarSyncException()
    }
    return body()
  }

  private suspend fun HttpResponse.toCalendarSyncException(): CloudApiException {
    val snippet = runCatching { bodyAsText().take(240) }
      .getOrNull()
      ?.replace(CONTROL_OR_WHITESPACE_REGEX, " ")
      ?.trim()
      ?.takeIf { it.isNotEmpty() }
    val baseMessage = when (status.value) {
      422 -> "Calendar sync payload was rejected due to a validation error (HTTP 422)."
      429 -> "Calendar sync rate limit reached (HTTP 429). Please retry shortly."
      in 500..599 -> "Calendar sync service is temporarily unavailable (HTTP ${status.value})."
      else -> "Calendar sync request failed (HTTP ${status.value})."
    }
    val message = if (snippet != null) "$baseMessage $snippet" else baseMessage
    return CloudApiException(status.value, message, snippet)
  }

  companion object {
    const val MAX_ICS_BYTES = 2 * 1024 * 1024
    const val MAX_REDIRECTS = 5
    const val ICS_CONNECT_TIMEOUT_MILLIS = 15_000L
    const val ICS_TIMEOUT_MILLIS = 30_000L
    private const val DEFAULT_BUFFER_SIZE = 8 * 1024
    private const val VCALENDAR_MARKER = "BEGIN:VCALENDAR"
    private const val NON_ICS_PAGE_MESSAGE =
      "Calendar link returned a web/sign-in page instead of an ICS feed. Organization-protected calendars may block public ICS links."
    private val REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
    private val TRANSIENT_STATUSES = setOf(502, 503, 504)
    private val ICS_TRANSIENT_STATUSES = setOf(429, 502, 503, 504)
    private val ICS_RETRY_DELAYS = longArrayOf(500L, 1_500L)
    private val CONTROL_OR_WHITESPACE_REGEX = Regex("[\\p{Cntrl}\\s]+")
  }
}
