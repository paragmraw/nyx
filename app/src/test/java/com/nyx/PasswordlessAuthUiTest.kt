package com.nyx

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.nyx.auth.QrCodeHelper
import com.nyx.core.domain.model.UserPreferences
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.auth.AuthState
import com.nyx.core.sync.CloudSyncState
import com.nyx.ui.ApproveDevicePairingDialog
import com.nyx.ui.PairingWaitDialog
import com.nyx.ui.SettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PasswordlessAuthUiTest {

  @get:Rule
  val composeRule = createComposeRule()

  @Test
  fun `signed-out SettingsScreen renders passkey and QR controls without password fields`() {
    var signInClicks = 0
    var registeredUsername: String? = null
    var startPairingClicks = 0

    composeRule.setContent {
      MaterialTheme {
        Box(modifier = Modifier.requiredHeight(2_400.dp)) {
          SettingsScreen(
            preferences = UserPreferences(),
            backupStatus = null,
            authState = AuthState(isSignedIn = false),
            cloudSyncState = CloudSyncState(),
            onSignInWithPasskey = { signInClicks += 1 },
            onRegisterWithPasskey = { registeredUsername = it },
            onStartPairing = { startPairingClicks += 1 },
            onSignOut = {},
            onSyncNow = {},
            onSelectThemeMode = {},
            onSelectAccent = {},
            onToggleDynamicColor = {},
            onToggleTranslucent = {},
            onToggleBiometricLock = {},
            onToggleDailyBriefings = {},
            onToggleQuickAddNotification = {},
            onExportJson = {},
            onExportCsv = {},
            onExportICal = {},
            onImportJson = {}
          )
        }
      }
    }

    composeRule.onNodeWithTag("cloud_passkey_sign_in_button")
      .assertIsDisplayed()
      .assertTextContains("Sign in with Passkey")
    composeRule.onNodeWithTag("cloud_username_field").assertIsDisplayed()
    composeRule.onNodeWithTag("cloud_passkey_register_button")
      .assertIsDisplayed()
      .assertTextContains("Create account with Passkey")
    composeRule.onNodeWithTag("cloud_link_device_button")
      .assertIsDisplayed()
      .assertTextContains("Link via QR or Code")

    // Zero legacy password or recovery controls.
    composeRule.onAllNodesWithText("Forgot password?", ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("Recovery code", substring = true, ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("Change password", substring = true, ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("Password", ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithTag("cloud_password_field").assertCountEquals(0)

    composeRule.onNodeWithTag("cloud_passkey_sign_in_button").performClick()
    assertEquals(1, signInClicks)

    composeRule.onNodeWithTag("cloud_username_field").performTextInput("alice")
    composeRule.onNodeWithTag("cloud_passkey_register_button").performClick()
    assertEquals("alice", registeredUsername)

    composeRule.onNodeWithTag("cloud_link_device_button").performClick()
    assertEquals(1, startPairingClicks)
  }

  @Test
  fun `signed-in SettingsScreen renders device linking and passkey management without password controls`() {
    composeRule.setContent {
      MaterialTheme {
        Box(modifier = Modifier.requiredHeight(2_400.dp)) {
          SettingsScreen(
            preferences = UserPreferences(),
            backupStatus = null,
            authState = AuthState(isSignedIn = true, accountId = "u1", username = "alice"),
            cloudSyncState = CloudSyncState(isSignedIn = true, username = "alice"),
            onSignInWithPasskey = {},
            onRegisterWithPasskey = {},
            onSignOut = {},
            onSyncNow = {},
            onSelectThemeMode = {},
            onSelectAccent = {},
            onToggleDynamicColor = {},
            onToggleTranslucent = {},
            onToggleBiometricLock = {},
            onToggleDailyBriefings = {},
            onToggleQuickAddNotification = {},
            onExportJson = {},
            onExportCsv = {},
            onExportICal = {},
            onImportJson = {}
          )
        }
      }
    }

    composeRule.onNodeWithTag("cloud_account_username").assertTextEquals("alice")
    composeRule.onNodeWithTag("cloud_approve_device_button")
      .assertIsDisplayed()
      .assertTextContains("Link a New Device")
    composeRule.onNodeWithTag("cloud_manage_devices_button")
      .assertIsDisplayed()
      .assertTextContains("Passkeys & Linked Devices")

    composeRule.onAllNodesWithText("Change password", substring = true, ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("Recovery code", substring = true, ignoreCase = true).assertCountEquals(0)
    composeRule.onAllNodesWithText("Forgot password?", ignoreCase = true).assertCountEquals(0)
  }

  @Test
  fun `QrCodeHelper encodes and decodes pairing payload and formats short codes`() {
    val payload = "nyx://pair?v=1&id=pair-123&token=secret-qr-token&code=ABCD2345"
    val bitmap = QrCodeHelper.encodeQrBitmap(payload, sizePx = 256)
    assertNotNull(bitmap)

    val decoded = QrCodeHelper.decodeQrFromBitmap(bitmap!!)
    assertEquals(payload, decoded)

    val parsed = QrCodeHelper.parsePairingQrPayload(decoded!!)
    assertNotNull(parsed)
    assertEquals("pair-123", parsed?.pairingId)
    assertEquals("secret-qr-token", parsed?.qrToken)
    assertEquals("ABCD2345", parsed?.shortCode)

    assertEquals("ABCDEFGH", QrCodeHelper.normalizeShortCode(" abcd - efgh "))
    assertEquals("ABCD-EFGH", QrCodeHelper.formatShortCode("abcdefgh"))
    assertNull(QrCodeHelper.parsePairingQrPayload("https://example.com/pair"))
  }

  @Test
  fun `PairingWaitDialog renders formatted shortCode, countdown and invokes cancel`() {
    var cancelled = false
    val pairing = PairingCreateResponse(
      pairingId = "pair-1",
      shortCode = "ABCDEFGH",
      qrPayload = "nyx://pair?v=1&id=pair-1&token=qt-1&code=ABCDEFGH",
      pollToken = "pt-1",
      expiresAt = "2026-12-26T07:02:30Z",
      expiresIn = 150
    )

    composeRule.setContent {
      MaterialTheme {
        PairingWaitDialog(
          pairing = pairing,
          remainingSeconds = 135L,
          error = null,
          onCancel = { cancelled = true }
        )
      }
    }

    composeRule.onNodeWithTag("pairing_wait_qr_image").assertIsDisplayed()
    composeRule.onNodeWithTag("pairing_wait_short_code").assertTextEquals("ABCD-EFGH")
    composeRule.onNodeWithTag("pairing_wait_countdown")
      .assertTextContains("2:15", substring = true)

    composeRule.onNodeWithTag("pairing_wait_cancel_button").performClick()
    assertEquals(true, cancelled)
  }

  @Test
  fun `ApproveDevicePairingDialog Enter Code mode triggers lookup and shows device preview`() {
    var lookedUpCode: String? = null
    var lookupResult by mutableStateOf<PairingLookupResponse?>(null)

    composeRule.setContent {
      MaterialTheme {
        ApproveDevicePairingDialog(
          isBusy = false,
          lookupResult = lookupResult,
          error = null,
          onLookup = { code ->
            lookedUpCode = code
            lookupResult = PairingLookupResponse(
              pairingId = "pair-1",
              deviceLabel = "Pixel Tablet",
              shortCode = "ABCDEFGH",
              expiresAt = "2026-12-26T07:02:30Z",
              expiresIn = 140
            )
          },
          onConfirmApprove = {},
          onClearLookup = { lookupResult = null },
          onDismiss = {}
        )
      }
    }

    composeRule.onNodeWithTag("pairing_code_input").performTextInput("abcd-efgh")
    composeRule.onNodeWithTag("pairing_lookup_button").performClick()

    assertEquals("ABCD-EFGH", lookedUpCode)
    composeRule.onNodeWithTag("pairing_lookup_device_label").assertTextEquals("Pixel Tablet")
    composeRule.onNodeWithTag("pairing_lookup_short_code").assertTextContains("ABCD-EFGH", substring = true)
    composeRule.onNodeWithTag("pairing_confirm_approve_button").assertExists()
    composeRule.onNodeWithText("Approve & Confirm").assertExists()
  }
}
