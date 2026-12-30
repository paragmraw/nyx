package com.nyx.core.network.app

import com.nyx.core.network.CloudConfig
import com.nyx.core.network.api.CloudApiException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class KtorAppReleaseApiTest {
  private val json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
  }

  @Test
  fun `latest release parses the published manifest without a bearer token`() = runTest {
    val engine = MockEngine { request ->
      assertEquals(HttpMethod.Get, request.method)
      assertEquals("/v1/app/latest", request.url.encodedPath)
      // The updater must work before sign-in, so this endpoint never carries an access token.
      assertNull(request.headers[HttpHeaders.Authorization])
      jsonResponse(
        """
        {"channel":"main","versionCode":48,"versionName":"1.0.48",
         "downloadUrl":"https://example.com/nyx-release.apk","sha256":"abc123",
         "sizeBytes":12345678,"commit":"deadbee","builtAt":"2026-01-01T00:00:00Z"}
        """.trimIndent()
      )
    }

    val info = api(engine).latestRelease()

    assertTrue(info.isKnown)
    assertEquals("main", info.channel)
    assertEquals(48, info.versionCode)
    assertEquals("1.0.48", info.versionName)
    assertEquals("https://example.com/nyx-release.apk", info.downloadUrl)
    assertEquals("abc123", info.sha256)
    assertEquals(12_345_678L, info.sizeBytes)
    assertEquals("deadbee", info.commit)
    assertEquals("2026-01-01T00:00:00Z", info.builtAt)
  }

  @Test
  fun `an unknown manifest reads as not known rather than as an older build`() = runTest {
    val engine = MockEngine {
      jsonResponse("""{"channel":"main","versionCode":0,"downloadUrl":"https://example.com/a.apk"}""")
    }

    val info = api(engine).latestRelease()

    assertFalse(info.isKnown)
    assertEquals(0, info.versionCode)
  }

  @Test
  fun `missing optional fields fall back to defaults`() = runTest {
    val engine = MockEngine { jsonResponse("{}") }

    val info = api(engine).latestRelease()

    assertEquals("main", info.channel)
    assertEquals(0, info.versionCode)
    assertEquals("", info.versionName)
    assertNull(info.downloadUrl)
    assertNull(info.sha256)
  }

  @Test
  fun `app config parses flags and values`() = runTest {
    val engine = MockEngine { request ->
      assertEquals("/v1/app/config", request.url.encodedPath)
      jsonResponse(
        """
        {"configVersion":3,"flags":{"appUpdateCheckEnabled":false},
         "values":{"updateCheckIntervalHours":6}}
        """.trimIndent()
      )
    }

    val config = api(engine).appConfig()

    assertEquals(3, config.configVersion)
    assertFalse(config.flag("appUpdateCheckEnabled", default = true))
    assertEquals(6, config.intValue("updateCheckIntervalHours", default = 24))
  }

  @Test
  fun `non success status raises a cloud api exception`() = runTest {
    val engine = MockEngine {
      respond(
        content = """{"detail":"boom"}""",
        status = HttpStatusCode.InternalServerError,
        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
      )
    }

    val error = runCatching { api(engine).latestRelease() }.exceptionOrNull()

    assertTrue(error is CloudApiException)
    assertEquals(500, (error as CloudApiException).httpStatus)
  }

  @Test
  fun `a serverless cold start is retried before giving up`() = runTest {
    val attempts = AtomicInteger(0)
    val engine = MockEngine {
      if (attempts.getAndIncrement() == 0) {
        respond(
          content = "",
          status = HttpStatusCode.ServiceUnavailable,
          headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
        )
      } else {
        jsonResponse("""{"versionCode":48,"versionName":"1.0.48"}""")
      }
    }

    val info = api(engine).latestRelease()

    assertEquals(48, info.versionCode)
    assertEquals(2, attempts.get())
  }

  private fun io.ktor.client.engine.mock.MockRequestHandleScope.jsonResponse(content: String) =
    respond(
      content = content,
      status = HttpStatusCode.OK,
      headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    )

  private fun api(engine: MockEngine): KtorAppReleaseApi {
    val client = HttpClient(engine) {
      install(ContentNegotiation) { json(json) }
      expectSuccess = false
    }
    return KtorAppReleaseApi(client = client, config = CloudConfig("https://cloud.example.com"))
  }
}
