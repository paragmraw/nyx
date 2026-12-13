package com.nyx.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudConfigTest {
  @Test
  fun `blank configuration compiles but explains required setup on use`() {
    val message = CloudConfig().validationError().orEmpty()
    assertTrue(message.contains("API_BASE_URL"))
  }

  @Test
  fun `non URL API configuration is rejected with actionable error`() {
    val message = CloudConfig(apiBaseUrl = "not a url").validationError()
    assertTrue(message.orEmpty().contains("absolute http(s) URL"))
  }

  @Test
  fun `valid configuration has no setup error`() {
    val config = CloudConfig("https://example.com/")
    assertNull(config.validationError())
    assertTrue(config.endpoint("/v1/sync/pull").endsWith("/v1/sync/pull"))
  }

  @Test
  fun `username and password sign-in needs no identity provider configuration`() {
    // The only cloud setting left is the API origin; nothing OAuth-specific is required.
    assertEquals("https://example.com", CloudConfig("https://example.com").apiBaseUrl)
  }
}
