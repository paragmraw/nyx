package com.nyx.update

import com.nyx.core.network.app.RemoteAppConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteAppConfigTest {

  private val json = Json { ignoreUnknownKeys = true }

  @Test
  fun `parses flags and values`() {
    val config = json.decodeFromString<RemoteAppConfig>(
      """
      {"configVersion":3,"flags":{"appUpdateCheckEnabled":false},
       "values":{"updateCheckIntervalHours":6}}
      """.trimIndent()
    )

    assertEquals(3, config.configVersion)
    assertFalse(config.flag("appUpdateCheckEnabled", default = true))
    assertEquals(6, config.intValue("updateCheckIntervalHours", default = 24))
  }

  @Test
  fun `missing keys fall back to the caller default`() {
    val config = json.decodeFromString<RemoteAppConfig>("{}")

    assertEquals(0, config.configVersion)
    assertTrue(config.flag("appUpdateCheckEnabled", default = true))
    assertEquals(24, config.intValue("updateCheckIntervalHours", default = 24))
  }

  @Test
  fun `wrongly typed values fall back instead of throwing`() {
    // A config typo must not be able to crash a client that shipped before the value existed.
    val config = json.decodeFromString<RemoteAppConfig>(
      """
      {"flags":{"appUpdateCheckEnabled":"yes"},
       "values":{"updateCheckIntervalHours":"soon"}}
      """.trimIndent()
    )

    assertTrue(config.flag("appUpdateCheckEnabled", default = true))
    assertEquals(24, config.intValue("updateCheckIntervalHours", default = 24))
  }
}
