package com.nyx.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap

import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag

import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nyx.auth.QrCodeHelper
import com.nyx.auth.QrCodeScannerView
import com.nyx.auth.findFragmentActivity
import com.nyx.core.designsystem.theme.NyxMonoFont
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import kotlinx.coroutines.delay
import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

@Composable
fun PairingWaitDialog(
  pairing: PairingCreateResponse,
  remainingSeconds: Long,
  error: String?,
  onGenerateNewCode: () -> Unit = {},
  onCancel: () -> Unit
) {
  val context = LocalContext.current
  // The QR payload and short code mint session tokens once approved: keep them out of the
  // Recents thumbnail, screenshots and screen recordings while the dialog is on screen.
  val view = LocalView.current
  DisposableEffect(view) {
    val window = (view.context as? Activity)?.window
    window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
  }
  val qrBitmap = remember(pairing.qrPayload) {
    QrCodeHelper.encodeQrBitmap(pairing.qrPayload, sizePx = 512)
  }
  val formattedCode = remember(pairing.shortCode) {
    QrCodeHelper.formatShortCode(pairing.shortCode)
  }
  var copiedFeedback by remember(pairing.pairingId) { mutableStateOf(false) }
  LaunchedEffect(copiedFeedback) {
    if (copiedFeedback) {
      delay(2_000L)
      copiedFeedback = false
    }
  }
  val isExpired = remainingSeconds <= 0L
  val mins = (remainingSeconds.coerceAtLeast(0L)) / 60L
  val secs = (remainingSeconds.coerceAtLeast(0L)) % 60L
  val countdownText = String.format(Locale.US, "%d:%02d", mins, secs)

  AlertDialog(
    onDismissRequest = onCancel,
    title = { Text("Link this device") },
    text = {
      // AlertDialog's text slot is a non-scrolling Box(weight(1f, fill = false)) that clips. At
      // 200% the QR, the instructions, the 38sp code and the countdown come to ~820dp, which
      // pushed the instructions, the QR and the buttons out of reach entirely.
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Text(
          text = "1. On a signed-in device, open Settings → Link a New Device.\n" +
            "2. Scan this QR code or enter the code below.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center
        )

        if (qrBitmap != null) {
          Box(
            modifier = Modifier
              // A fixed 200dp square pushed the dialog past the viewport at 200%; capping the
              // width and deriving the height from it keeps the QR square and on screen.
              .widthIn(max = 200.dp)
              .aspectRatio(1f)
              // The white backing is deliberate, not a leftover: the QR modules are black on
              // transparent, so on Nyx's dark surface the code would not scan at all.
              .clip(MaterialTheme.shapes.medium)
              .background(Color.White)
              .alpha(if (isExpired) 0.25f else 1f)
              .padding(8.dp),
            contentAlignment = Alignment.Center
          ) {
            Image(
              bitmap = qrBitmap.asImageBitmap(),
              contentDescription = "Device pairing QR code",
              modifier = Modifier
                .fillMaxSize()
                .testTag("pairing_wait_qr_image")
            )
          }
        }

        // FlowRow rather than Row: at 200% the 38sp code plus the Copy button no longer fit on
        // one line, and the button was being pushed off the edge of the dialog.
        FlowRow(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.Center,
          itemVerticalAlignment = Alignment.CenterVertically
        ) {
          SelectionContainer {
            Text(
              text = formattedCode,
              style = MaterialTheme.typography.headlineSmall.copy(fontFamily = NyxMonoFont),
              modifier = Modifier
                .alpha(if (isExpired) 0.45f else 1f)
                .testTag("pairing_wait_short_code")
            )
          }
          if (!isExpired) {
            TextButton(
              onClick = {
                // Mark the clip sensitive so it is hidden from the Android 13+ clipboard preview
                // and not indexed by the keyboard.
                val clip = ClipData.newPlainText("pairing code", formattedCode)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                  clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                  }
                }
                val systemClipboard =
                  context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                systemClipboard.setPrimaryClip(clip)
                copiedFeedback = true
              },
              modifier = Modifier.testTag("pairing_wait_copy_button")
            ) {
              Icon(
                imageVector = Icons.Outlined.ContentCopy,
                // The button already reads "Copy"; a second label here made TalkBack say it
                // twice ("Copy pairing code, Copy").
                contentDescription = null,
                modifier = Modifier.size(16.dp)
              )
              Spacer(Modifier.size(4.dp))
              Text(
                text = if (copiedFeedback) "Copied" else "Copy",
                // A polite live region announces the change to "Copied" — the label swaps in
                // place, so without it the confirmation was silent to a screen reader.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
              )
            }
          }
        }

        Text(
          text = if (!isExpired) {
            "Waiting for approval… expires in $countdownText"
          } else {
            "Pairing code expired."
          },
          style = MaterialTheme.typography.bodySmall,
          color = if (isExpired) {
            MaterialTheme.colorScheme.error
          } else {
            MaterialTheme.colorScheme.onSurfaceVariant
          },
          modifier = Modifier.testTag("pairing_wait_countdown")
        )

        if (error != null) {
          Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("pairing_wait_error")
          )
        }
      }
    },
    confirmButton = {
      if (isExpired || error != null) {
        Button(
          onClick = onGenerateNewCode,
          modifier = Modifier.testTag("pairing_wait_retry_button")
        ) { Text("Generate new code") }
      }
    },
    dismissButton = {
      TextButton(
        onClick = onCancel,
        modifier = Modifier.testTag("pairing_wait_cancel_button")
      ) { Text("Cancel") }
    }
  )
}

private enum class PairingInputTab {
  SCAN_QR,
  ENTER_CODE
}

private val dismissedPairingBiometricErrors = setOf(
  BiometricPrompt.ERROR_USER_CANCELED,
  BiometricPrompt.ERROR_NEGATIVE_BUTTON,
  BiometricPrompt.ERROR_CANCELED
)

@Composable
fun ApproveDevicePairingDialog(
  isBusy: Boolean,
  lookupResult: PairingLookupResponse?,
  approvedDeviceLabel: String? = null,
  error: String?,
  onLookup: (String) -> Unit,
  onConfirmApprove: (PairingLookupResponse) -> Unit,
  onClearLookup: () -> Unit,
  onClearError: () -> Unit = {},
  onDismiss: () -> Unit
) {
  val context = LocalContext.current
  var selectedTab by rememberSaveable { mutableStateOf(PairingInputTab.SCAN_QR) }
  var codeInput by rememberSaveable { mutableStateOf("") }
  var biometricError by remember { mutableStateOf<String?>(null) }
  var cameraError by remember { mutableStateOf<String?>(null) }
  var lookupRemainingSeconds by remember(lookupResult) {
    mutableStateOf(lookupResult?.expiresIn?.coerceAtLeast(0L) ?: 0L)
  }
  LaunchedEffect(lookupResult) {
    val target = lookupResult ?: return@LaunchedEffect
    val expiresAtMillis = System.currentTimeMillis() + (target.expiresIn.coerceAtLeast(0L) * 1_000L)
    while (true) {
      val remaining = ((expiresAtMillis - System.currentTimeMillis()) / 1_000L).coerceAtLeast(0L)
      lookupRemainingSeconds = remaining
      if (remaining <= 0L) break
      delay(1_000L)
    }
  }
  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
        PackageManager.PERMISSION_GRANTED
    )
  }
  var requestedCameraOnce by remember { mutableStateOf(false) }

  val cameraPermissionLauncher = rememberLauncherForActivityResult(
    ActivityResultContracts.RequestPermission()
  ) { granted ->
    hasCameraPermission = granted
    if (!granted) {
      cameraError = "Camera permission is needed to scan QR codes. You can enter the code manually."
    } else {
      cameraError = null
    }
  }

  LaunchedEffect(selectedTab, lookupResult, approvedDeviceLabel) {
    if (selectedTab == PairingInputTab.SCAN_QR &&
      lookupResult == null &&
      approvedDeviceLabel == null &&
      !hasCameraPermission &&
      !requestedCameraOnce
    ) {
      requestedCameraOnce = true
      cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  val authenticators = remember {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.BIOMETRIC_WEAK or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
      BiometricManager.Authenticators.BIOMETRIC_WEAK
    }
  }
  val canAuthenticate = remember(context, lookupResult) {
    BiometricManager.from(context).canAuthenticate(authenticators) ==
      BiometricManager.BIOMETRIC_SUCCESS
  }
  val hostActivity = remember(context) { context.findFragmentActivity() }
  val biometricAvailable = canAuthenticate && hostActivity != null

  fun launchApprovalPrompt(host: FragmentActivity, target: PairingLookupResponse) {
    biometricError = null
    val prompt = BiometricPrompt(
      host,
      ContextCompat.getMainExecutor(host),
      object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          onConfirmApprove(target)
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          if (errorCode !in dismissedPairingBiometricErrors) {
            biometricError = errString.toString()
          }
        }

        override fun onAuthenticationFailed() {
          biometricError = "Biometric verification failed. Try again."
        }
      }
    )

    val builder = BiometricPrompt.PromptInfo.Builder()
      .setTitle("Approve device linking")
      .setSubtitle(
        "Link ${target.deviceLabel} (${QrCodeHelper.formatShortCode(target.shortCode)})"
      )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setAllowedAuthenticators(authenticators)
    } else {
      builder.setNegativeButtonText("Cancel")
    }
    runCatching { prompt.authenticate(builder.build()) }
      .onFailure { err ->
        biometricError = err.message ?: "Unable to start biometric verification."
      }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text(if (approvedDeviceLabel != null) "Device linked" else "Link a New Device") },
    text = {
      // AlertDialog's text slot does not scroll and clips. With a 220dp preview, the tab chips,
      // the code field and up to four error texts the dialog ran well past the viewport at 200%,
      // leaving the lookup and approve buttons unreachable. imePadding keeps the code field
      // above the keyboard, which matters here because this dialog has its own window.
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .imePadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        if (approvedDeviceLabel != null) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(
              imageVector = Icons.Rounded.CheckCircle,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(48.dp)
            )
            Text(
              text = "$approvedDeviceLabel is now signed in to your Nyx account.",
              style = MaterialTheme.typography.bodyMedium,
              textAlign = TextAlign.Center,
              modifier = Modifier.testTag("pairing_approved_message")
            )
            Text(
              text = "It will finish syncing automatically in a few seconds.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              textAlign = TextAlign.Center
            )
          }
        } else if (lookupResult == null) {
          // FlowRow: two chips in a fixed Row had no room to wrap at large font scales.
          FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            FilterChip(
              selected = selectedTab == PairingInputTab.SCAN_QR,
              onClick = {
                if (selectedTab != PairingInputTab.SCAN_QR) {
                  selectedTab = PairingInputTab.SCAN_QR
                  biometricError = null
                  onClearError()
                }
              },
              label = { Text("Scan QR") },
              leadingIcon = {
                Icon(
                  imageVector = Icons.Outlined.QrCodeScanner,
                  contentDescription = null,
                  modifier = Modifier.size(16.dp)
                )
              },
              modifier = Modifier.testTag("pairing_tab_scan_qr")
            )
            FilterChip(
              selected = selectedTab == PairingInputTab.ENTER_CODE,
              onClick = {
                if (selectedTab != PairingInputTab.ENTER_CODE) {
                  selectedTab = PairingInputTab.ENTER_CODE
                  biometricError = null
                  onClearError()
                }
              },
              label = { Text("Enter Code") },
              modifier = Modifier.testTag("pairing_tab_enter_code")
            )
          }

          if (selectedTab == PairingInputTab.SCAN_QR) {
            if (hasCameraPermission && cameraError == null) {
              QrCodeScannerView(
                onQrDetected = { scanned -> onLookup(scanned) },
                scanEnabled = !isBusy && error == null,
                onCameraError = { msg -> cameraError = msg },
                modifier = Modifier
                  .fillMaxWidth()
                  // A ceiling rather than a fixed height so the preview gives way on a short
                  // landscape viewport instead of pushing the dialog's own buttons out.
                  .heightIn(max = 220.dp)
                  .clip(MaterialTheme.shapes.medium)
                  .testTag("pairing_qr_scanner_view")
              )
              Text(
                text = "Point the camera at the QR code shown on your new device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
              if (error != null) {
                OutlinedButton(
                  onClick = onClearError,
                  modifier = Modifier.testTag("pairing_retry_scan_button")
                ) { Text("Try scanning again") }
              }
            } else {
              Text(
                text = cameraError
                  ?: "Camera access is required to scan the QR code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pairing_camera_fallback_message")
              )
              // FlowRow: the two fallback actions sat in a Row, so at 200% "Enter code instead"
              // ran off the edge of the dialog.
              FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasCameraPermission) {
                  OutlinedButton(
                    onClick = {
                      cameraError = null
                      cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                  ) { Text("Allow camera") }
                }
                TextButton(
                  onClick = {
                    selectedTab = PairingInputTab.ENTER_CODE
                    onClearError()
                  }
                ) { Text("Enter code instead") }
              }
            }
          } else {
            Text(
              text = "Enter the 8-character pairing code shown on the new device.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            val normalizedLength = QrCodeHelper.normalizeShortCode(codeInput).length
            OutlinedTextField(
              value = codeInput,
              onValueChange = { raw ->
                val clean = QrCodeHelper.normalizeShortCode(raw).take(8)
                codeInput = if (clean.length > 4) {
                  "${clean.take(4)}-${clean.drop(4)}"
                } else {
                  clean
                }
                if (error != null) onClearError()
              },
              label = { Text("Pairing code (e.g. ABCD-EFGH)") },
              singleLine = true,
              enabled = !isBusy,
              supportingText = {
                Text("$normalizedLength/8 characters")
              },
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                imeAction = ImeAction.Done
              ),
              keyboardActions = KeyboardActions(
                onDone = {
                  if (!isBusy && normalizedLength == 8) onLookup(codeInput)
                }
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("pairing_code_input")
            )
            Button(
              onClick = { onLookup(codeInput) },
              enabled = !isBusy && normalizedLength == 8,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("pairing_lookup_button")
            ) {
              Text(if (isBusy) "Looking up…" else "Look up")
            }
          }
        } else {
          val lookupExpired = lookupRemainingSeconds <= 0L
          val lookupMins = (lookupRemainingSeconds.coerceAtLeast(0L)) / 60L
          val lookupSecs = (lookupRemainingSeconds.coerceAtLeast(0L)) % 60L
          val lookupCountdown = String.format(Locale.US, "%d:%02d", lookupMins, lookupSecs)

          Text(
            text = "Confirm that you want to sign in this device to your Nyx account:",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .clip(MaterialTheme.shapes.small)
              .background(MaterialTheme.colorScheme.surfaceContainerHigh)
              .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
          ) {
            Text(
              text = lookupResult.deviceLabel,
              style = MaterialTheme.typography.titleSmall,
              modifier = Modifier.testTag("pairing_lookup_device_label")
            )
            lookupResult.requesterIp?.takeIf { it.isNotBlank() }?.let { ip ->
              Text(
                text = "Requested from $ip",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pairing_lookup_requester_ip")
              )
            }
            Text(
              text = "Code: ${QrCodeHelper.formatShortCode(lookupResult.shortCode)}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
              modifier = Modifier.testTag("pairing_lookup_short_code")
            )
            Text(
              text = if (lookupExpired) {
                "Expired"
              } else {
                "Expires in $lookupCountdown"
              },
              style = MaterialTheme.typography.bodySmall,
              color = if (lookupExpired) {
                MaterialTheme.colorScheme.error
              } else {
                MaterialTheme.colorScheme.onSurfaceVariant
              },
              modifier = Modifier.testTag("pairing_lookup_countdown")
            )
          }

          Text(
            text = "Only approve if you just generated this code on a device you own. If someone sent you " +
              "this code or QR, close this dialog — approving would sign their device into your account.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("pairing_lookup_warning")
          )

          if (lookupExpired) {
            Text(
              text = "This pairing code expired. Generate a new code on the other device.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.testTag("pairing_lookup_expired_message")
            )
          } else if (!biometricAvailable) {
            Text(
              text = "Set up a fingerprint or screen lock in Android Settings to approve device linking.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.testTag("pairing_biometric_unavailable_message")
            )
          }

          Button(
            onClick = {
              val host = hostActivity
              if (host != null && biometricAvailable && !lookupExpired) {
                launchApprovalPrompt(host, lookupResult)
              }
            },
            enabled = !isBusy && biometricAvailable && !lookupExpired,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("pairing_confirm_approve_button")
          ) {
            Icon(
              imageVector = Icons.Rounded.Fingerprint,
              contentDescription = null,
              modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text(if (isBusy) "Approving…" else "Approve & Confirm")
          }

          TextButton(
            onClick = {
              biometricError = null
              onClearLookup()
            },
            enabled = !isBusy
          ) { Text("Look up another code") }
        }

        if (approvedDeviceLabel == null) {
          val activeError = biometricError ?: error
          if (activeError != null) {
            Text(
              text = activeError,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              modifier = Modifier.testTag("pairing_approve_error")
            )
          }
        }
      }
    },
    confirmButton = {
      if (approvedDeviceLabel != null) {
        Button(
          onClick = onDismiss,
          modifier = Modifier.testTag("pairing_approve_done_button")
        ) { Text("Done") }
      }
    },
    dismissButton = {
      if (approvedDeviceLabel != null) {
        TextButton(
          onClick = {
            codeInput = ""
            biometricError = null
            onClearLookup()
          },
          modifier = Modifier.testTag("pairing_approve_another_button")
        ) { Text("Link another device") }
      } else {
        TextButton(
          onClick = onDismiss,
          enabled = !isBusy,
          modifier = Modifier.testTag("pairing_approve_cancel_button")
        ) { Text("Close") }
      }
    }
  )
}

@Composable
fun PasskeysAndDevicesDialog(
  passkeys: List<PasskeyCredentialSummary>,
  devices: List<LinkedDeviceSummary>,
  isLoading: Boolean,
  isBusy: Boolean,
  error: String?,
  onAddPasskey: () -> Unit,
  onDeletePasskey: (String) -> Unit,
  onRevokeDevice: (String) -> Unit,
  onDismiss: () -> Unit
) {
  var passkeyToDelete by remember { mutableStateOf<PasskeyCredentialSummary?>(null) }
  var deviceToRevoke by remember { mutableStateOf<LinkedDeviceSummary?>(null) }

  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Passkeys & Linked Devices") },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Button(
          onClick = onAddPasskey,
          enabled = !isBusy,
          modifier = Modifier
            .fillMaxWidth()
            .testTag("manage_add_passkey_button")
        ) {
          Icon(
            imageVector = Icons.Outlined.Key,
            contentDescription = null,
            modifier = Modifier.size(18.dp)
          )
          Spacer(Modifier.size(8.dp))
          Text("Add passkey to this device")
        }

        if (error != null) {
          Text(
            text = error,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("manage_devices_error")
          )
        }

        if (isLoading) {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 16.dp),
            contentAlignment = Alignment.Center
          ) {
            CircularProgressIndicator(
              modifier = Modifier
                .size(32.dp)
                // A spinner has no text for TalkBack to fall back on, so it announced nothing
                // at all while the lists were loading.
                .semantics { contentDescription = "Loading passkeys and devices" }
            )
          }
        } else {
          LazyColumn(
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(max = 320.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            item {
              Text(
                text = "Registered Passkeys (${passkeys.size})",
                style = MaterialTheme.typography.titleSmall
              )
              Text(
                text = "Used to sign in on your devices",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (passkeys.isEmpty()) {
              item {
                Text(
                  text = "No passkeys registered yet.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            } else {
              val isLastPasskey = passkeys.size <= 1
              items(passkeys, key = { "pk_${it.id}" }) { item ->
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Key,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(18.dp)
                    )
                    Column {
                      Text(
                        text = item.deviceLabel,
                        style = MaterialTheme.typography.bodyMedium
                      )
                      Text(
                        text = formatUsageTimestamps(item.createdAt, item.lastUsedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }
                  IconButton(
                    onClick = { passkeyToDelete = item },
                    enabled = !isBusy && !isLastPasskey,
                    modifier = Modifier.testTag("delete_passkey_${item.id}")
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Delete,
                      contentDescription = "Remove passkey"
                    )
                  }
                }
              }
              if (isLastPasskey) {
                item {
                  Text(
                    text = "At least one passkey is required so you don't lose access.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("last_passkey_guard_note")
                  )
                }
              }
            }

            item {
              HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
              Text(
                text = "Linked Devices (${devices.size})",
                style = MaterialTheme.typography.titleSmall
              )
              Text(
                text = "Active signed-in sessions — revoke any lost device",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            }
            if (devices.isEmpty()) {
              item {
                Text(
                  text = "No active device sessions.",
                  style = MaterialTheme.typography.bodySmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant
                )
              }
            } else {
              items(devices, key = { "dev_${it.id}" }) { device ->
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Devices,
                      contentDescription = null,
                      tint = MaterialTheme.colorScheme.primary,
                      modifier = Modifier.size(18.dp)
                    )
                    Column {
                      Text(
                        text = device.deviceLabel?.takeIf { it.isNotBlank() } ?: "Android device",
                        style = MaterialTheme.typography.bodyMedium
                      )
                      Text(
                        text = formatUsageTimestamps(device.createdAt, device.lastUsedAt),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                      )
                    }
                  }
                  TextButton(
                    onClick = { deviceToRevoke = device },
                    enabled = !isBusy,
                    modifier = Modifier.testTag("revoke_device_${device.id}")
                  ) { Text("Revoke") }
                }
              }
            }
          }
        }
      }
    },
    confirmButton = {
      TextButton(
        onClick = onDismiss,
        modifier = Modifier.testTag("manage_devices_close_button")
      ) { Text("Done") }
    }
  )

  passkeyToDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { passkeyToDelete = null },
      title = { Text("Remove passkey?") },
      text = {
        Text(
          "You won't be able to sign in with \"${target.deviceLabel}\" anymore. Other passkeys and linked devices will keep working."
        )
      },
      confirmButton = {
        Button(
          onClick = {
            passkeyToDelete = null
            onDeletePasskey(target.id)
          },
          modifier = Modifier.testTag("confirm_delete_passkey_button")
        ) { Text("Remove") }
      },
      dismissButton = {
        TextButton(onClick = { passkeyToDelete = null }) { Text("Cancel") }
      }
    )
  }

  deviceToRevoke?.let { target ->
    val label = target.deviceLabel?.takeIf { it.isNotBlank() } ?: "Android device"
    AlertDialog(
      onDismissRequest = { deviceToRevoke = null },
      title = { Text("Revoke $label?") },
      text = {
        Text("This device will be signed out and stop syncing until linked again.")
      },
      confirmButton = {
        Button(
          onClick = {
            deviceToRevoke = null
            onRevokeDevice(target.id)
          },
          modifier = Modifier.testTag("confirm_revoke_device_button")
        ) { Text("Revoke") }
      },
      dismissButton = {
        TextButton(onClick = { deviceToRevoke = null }) { Text("Cancel") }
      }
    )
  }
}

private fun formatUsageTimestamps(createdAt: String, lastUsedAt: String?): String {
  val createdShort = formatIsoDate(createdAt)
  val usedShort = lastUsedAt?.takeIf { it.isNotBlank() }?.let(::formatIsoDate)
  return if (usedShort != null) {
    "Added $createdShort • Last used $usedShort"
  } else {
    "Added $createdShort"
  }
}

private fun formatIsoDate(iso: String): String {
  if (iso.isBlank()) return "Unknown"
  val candidate = iso.trim()
  val patterns = listOf(
    "yyyy-MM-dd'T'HH:mm:ss.SSSSSSX",
    "yyyy-MM-dd'T'HH:mm:ss.SSSX",
    "yyyy-MM-dd'T'HH:mm:ssX",
    "yyyy-MM-dd'T'HH:mm:ss"
  )
  val outputFormat = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.getDefault())
  for (pattern in patterns) {
    val parsed = runCatching {
      SimpleDateFormat(pattern, Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
      }.parse(candidate)
    }.getOrNull()
    if (parsed != null) return outputFormat.format(parsed)
  }
  return candidate.take(10).ifBlank { "Unknown" }
}
