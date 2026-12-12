package com.example.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigTest {
  @Test
  fun `blank configuration compiles but explains required setup on use`() {
    val message = CloudConfig().validationError().orEmpty()
    assertTrue(message.contains("API_BASE_URL"))
    assertTrue(message.contains("GOOGLE_WEB_CLIENT_ID"))
  }

  @Test
  fun `non URL API configuration is rejected with actionable error`() {
    val message = CloudConfig(apiBaseUrl = "not a url", googleWebClientId = "client").validationError()
    assertTrue(message.orEmpty().contains("absolute http(s) URL"))
  }

  @Test
  fun `valid blank free configuration has no setup error`() {
    val config = CloudConfig("https://example.com/", "web-client")
    assertFalse(config.validationError() != null)
    assertTrue(config.endpoint("/v1/sync/pull").endsWith("/v1/sync/pull"))
  }
}
