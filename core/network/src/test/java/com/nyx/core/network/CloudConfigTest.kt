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
    assertTrue(message.orEmpty().contains("absolute https URL"))
  }

  @Test
  fun `plain http API configuration is rejected`() {
    val message = CloudConfig(apiBaseUrl = "http://example.com").validationError()
    assertTrue(message.orEmpty().contains("absolute https URL"))
  }

  @Test
  fun `valid configuration has no setup error`() {
    val config = CloudConfig("https://example.com/")
    assertNull(config.validationError())
    assertTrue(config.endpoint("/v1/sync/pull").endsWith("/v1/sync/pull"))
  }

  @Test
  fun `passwordless auth needs only the API origin configuration`() {
    // The only cloud setting left is the API origin; nothing OAuth-specific is required.
    assertEquals("https://example.com", CloudConfig("https://example.com").apiBaseUrl)
  }
}
