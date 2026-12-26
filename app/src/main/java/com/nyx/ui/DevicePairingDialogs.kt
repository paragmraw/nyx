package com.nyx.ui

import android.Manifest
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.QrCodeScanner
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nyx.auth.QrCodeHelper
import com.nyx.auth.QrCodeScannerView
import com.nyx.auth.findFragmentActivity
import com.nyx.core.network.api.LinkedDeviceSummary
import com.nyx.core.network.api.PairingCreateResponse
import com.nyx.core.network.api.PairingLookupResponse
import com.nyx.core.network.api.PasskeyCredentialSummary
import java.util.Locale

@Composable
fun PairingWaitDialog(
  pairing: PairingCreateResponse,
  remainingSeconds: Long,
  error: String?,
  onCancel: () -> Unit
) {
  val qrBitmap = remember(pairing.qrPayload) {
    QrCodeHelper.encodeQrBitmap(pairing.qrPayload, sizePx = 512)
  }
  val formattedCode = remember(pairing.shortCode) {
    QrCodeHelper.formatShortCode(pairing.shortCode)
  }
  val mins = (remainingSeconds.coerceAtLeast(0L)) / 60L
  val secs = (remainingSeconds.coerceAtLeast(0L)) % 60L
  val countdownText = String.format(Locale.US, "%d:%02d", mins, secs)

  AlertDialog(
    onDismissRequest = onCancel,
    title = { Text("Link this device") },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Text(
          text = "Open Nyx on an already signed-in device, go to Settings -> Link a New Device, " +
            "and scan this QR code or enter the code below.",
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center
        )

        if (qrBitmap != null) {
          Box(
            modifier = Modifier
              .size(200.dp)
              .clip(MaterialTheme.shapes.medium)
              .background(Color.White)
              .padding(8.dp),
            contentAlignment = Alignment.Center
          ) {
            Image(
              bitmap = qrBitmap.asImageBitmap(),
              contentDescription = "Device pairing QR code",
              modifier = Modifier
                .size(184.dp)
                .testTag("pairing_wait_qr_image")
            )
          }
        }

        SelectionContainer {
          Text(
            text = formattedCode,
            style = MaterialTheme.typography.headlineSmall.copy(
              fontFamily = FontFamily.Monospace,
              fontWeight = FontWeight.Bold
            ),
            modifier = Modifier.testTag("pairing_wait_short_code")
          )
        }

        Text(
          text = if (remainingSeconds > 0L) {
            "Waiting for approval… expires in $countdownText"
          } else {
            "Pairing code expired."
          },
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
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
  error: String?,
  onLookup: (String) -> Unit,
  onConfirmApprove: (PairingLookupResponse) -> Unit,
  onClearLookup: () -> Unit,
  onDismiss: () -> Unit
) {
  val context = LocalContext.current
  var selectedTab by rememberSaveable { mutableStateOf(PairingInputTab.ENTER_CODE) }
  var codeInput by rememberSaveable { mutableStateOf("") }
  var biometricError by remember { mutableStateOf<String?>(null) }
  var cameraError by remember { mutableStateOf<String?>(null) }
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

  LaunchedEffect(selectedTab, lookupResult) {
    if (selectedTab == PairingInputTab.SCAN_QR &&
      lookupResult == null &&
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
    title = { Text("Link a New Device") },
    text = {
      Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        if (lookupResult == null) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            FilterChip(
              selected = selectedTab == PairingInputTab.SCAN_QR,
              onClick = { selectedTab = PairingInputTab.SCAN_QR },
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
              onClick = { selectedTab = PairingInputTab.ENTER_CODE },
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
                  .height(220.dp)
                  .clip(MaterialTheme.shapes.medium)
                  .testTag("pairing_qr_scanner_view")
              )
              Text(
                text = "Point the camera at the QR code shown on your new device.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            } else {
              Text(
                text = cameraError
                  ?: "Camera access is required to scan the QR code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("pairing_camera_fallback_message")
              )
              Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasCameraPermission) {
                  OutlinedButton(
                    onClick = {
                      cameraError = null
                      cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                  ) { Text("Allow camera") }
                }
                TextButton(
                  onClick = { selectedTab = PairingInputTab.ENTER_CODE }
                ) { Text("Enter code instead") }
              }
            }
          } else {
            Text(
              text = "Enter the 8-character pairing code shown on the new device.",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
              value = codeInput,
              onValueChange = { codeInput = it.uppercase() },
              label = { Text("Pairing code (e.g. ABCD-EFGH)") },
              singleLine = true,
              enabled = !isBusy,
              keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                imeAction = ImeAction.Done
              ),
              keyboardActions = KeyboardActions(
                onDone = {
                  if (!isBusy && codeInput.isNotBlank()) onLookup(codeInput)
                }
              ),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("pairing_code_input")
            )
            Button(
              onClick = { onLookup(codeInput) },
              enabled = !isBusy && codeInput.isNotBlank(),
              modifier = Modifier
                .fillMaxWidth()
                .testTag("pairing_lookup_button")
            ) {
              Text(if (isBusy) "Looking up…" else "Look up")
            }
          }
        } else {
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
            Text(
              text = "Code: ${QrCodeHelper.formatShortCode(lookupResult.shortCode)}",
              style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
              modifier = Modifier.testTag("pairing_lookup_short_code")
            )
            Text(
              text = "Expires in ${lookupResult.expiresIn}s",
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )
          }

          if (!biometricAvailable) {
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
              if (host != null && biometricAvailable) {
                launchApprovalPrompt(host, lookupResult)
              }
            },
            enabled = !isBusy && biometricAvailable,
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
    },
    confirmButton = {},
    dismissButton = {
      TextButton(
        onClick = onDismiss,
        enabled = !isBusy,
        modifier = Modifier.testTag("pairing_approve_cancel_button")
      ) { Text("Close") }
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
            CircularProgressIndicator(modifier = Modifier.size(28.dp))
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
                    onClick = { onDeletePasskey(item.id) },
                    enabled = !isBusy,
                    modifier = Modifier.testTag("delete_passkey_${item.id}")
                  ) {
                    Icon(
                      imageVector = Icons.Outlined.Delete,
                      contentDescription = "Remove passkey"
                    )
                  }
                }
              }
            }

            item {
              HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
              Text(
                text = "Linked Devices (${devices.size})",
                style = MaterialTheme.typography.titleSmall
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
                    onClick = { onRevokeDevice(device.id) },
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
}

private fun formatUsageTimestamps(createdAt: String, lastUsedAt: String?): String {
  val createdShort = createdAt.take(10).ifBlank { "Unknown" }
  val usedShort = lastUsedAt?.take(10)?.takeIf { it.isNotBlank() }
  return if (usedShort != null) {
    "Added $createdShort • Last used $usedShort"
  } else {
    "Added $createdShort"
  }
}
