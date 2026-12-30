package com.nyx.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdateLogicTest {

  @get:Rule
  val tempFolder = TemporaryFolder()

  @Test
  fun `a higher published versionCode is an update`() {
    assertTrue(isNewerVersion(installedVersionCode = 47, publishedVersionCode = 48))
  }

  @Test
  fun `the same versionCode is not an update`() {
    assertFalse(isNewerVersion(installedVersionCode = 47, publishedVersionCode = 47))
  }

  @Test
  fun `a lower published versionCode is never treated as an update`() {
    // PackageInstaller would reject it as a downgrade, so offering it would be a dead end.
    assertFalse(isNewerVersion(installedVersionCode = 47, publishedVersionCode = 46))
  }

  @Test
  fun `the unknown manifest sentinel never reads as an update`() {
    assertFalse(isNewerVersion(installedVersionCode = 47, publishedVersionCode = 0))
  }

  @Test
  fun `sha256 matches the known digest of a payload`() {
    val file = tempFolder.newFile("payload.bin").apply { writeText("abc") }

    assertEquals(
      "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
      sha256Hex(file)
    )
  }

  @Test
  fun `sha256 of an empty file matches the empty digest`() {
    val file = tempFolder.newFile("empty.bin")

    assertEquals(
      "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      sha256Hex(file)
    )
  }
}
