package com.nyx.ui

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.nyx.core.designsystem.components.NyxSurfaceCard

/** Biometrics are unusable for good (enrolment cleared, sensor gone), not just unavailable now. */
private val unusableBiometrics = setOf(
  BiometricPrompt.ERROR_NO_BIOMETRICS,
  BiometricPrompt.ERROR_HW_NOT_PRESENT
)

/** The user backed out of the prompt on purpose; that is not an error worth a banner. */
private val dismissedPromptErrors = setOf(
  BiometricPrompt.ERROR_USER_CANCELED,
  BiometricPrompt.ERROR_NEGATIVE_BUTTON,
  BiometricPrompt.ERROR_CANCELED
)

/**
 * Startup gate for the opt-in app lock.
 *
 * Biometrics are the *entire* gate: Nyx stores no PIN or other unlock secret of its own, so the
 * only credentials involved are the ones the platform already owns (a fingerprint, or the device
 * screen lock when the OS offers it through the same prompt). That also means the gate must never
 * be able to strand the user — if the device cannot offer biometric authentication at all (no
 * enrolment, no sensor, or the last fingerprint was removed) the gate opens instead of locking the
 * workspace behind something unavailable.
 */
@Composable
fun BiometricLockGate(
  isLockEnabled: Boolean,
  content: @Composable () -> Unit
) {
  val context = LocalContext.current
  val activity = context as? FragmentActivity

  // Android 11+ can additionally accept the device credential (PIN/pattern/password) in the same
  // prompt. That is the OS's own screen lock, not a secret Nyx persists.
  val biometricsPresent = remember(context) {
    val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
      BiometricManager.Authenticators.BIOMETRIC_WEAK
    }
    BiometricManager.from(context).canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
  }

  // BiometricPrompt needs a FragmentActivity; without one there is no way to authenticate, so the
  // gate has to open rather than present a screen whose only button cannot do anything.
  val canUseBiometric = (activity != null) && biometricsPresent

  var isUnlocked by remember(isLockEnabled, canUseBiometric) {
    mutableStateOf(!isLockEnabled || !canUseBiometric)
  }
  var errorText by remember { mutableStateOf<String?>(null) }

  if (!isLockEnabled || !canUseBiometric || isUnlocked) {
    content()
    return
  }

  fun launchBiometricPrompt(host: FragmentActivity) {
    errorText = null
    val prompt = BiometricPrompt(
      host,
      ContextCompat.getMainExecutor(host),
      object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          isUnlocked = true
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          when (errorCode) {
            // Biometrics became permanently unusable after the pre-flight check above. With no PIN
            // to fall back to, do not trap the user behind an authenticator that cannot run.
            in unusableBiometrics -> isUnlocked = true
            in dismissedPromptErrors -> errorText = null
            else -> errorText = errString.toString()
          }
        }

        override fun onAuthenticationFailed() {
          errorText = "Fingerprint not recognized. Try again."
        }
      }
    )

    val builder = BiometricPrompt.PromptInfo.Builder()
      .setTitle("Unlock Nyx")
      .setSubtitle("Authenticate to access your tasks, notes, and focus workspace")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setAllowedAuthenticators(
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
      )
    } else {
      // Below Android 11 the device credential cannot ride along in this prompt, so biometrics are
      // the only option (and canUseBiometric already confirmed an enrolment exists).
      builder.setNegativeButtonText("Cancel")
    }
    runCatching { prompt.authenticate(builder.build()) }
  }

  LaunchedEffect(Unit) { launchBiometricPrompt(activity) }

  Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        // In landscape the 411dp-tall viewport at 200% is shorter than this card, and with no
        // scroll the Unlock button was simply cut off. safeDrawing keeps the card clear of the
        // status bar, the gesture handle and any cutout, since this gate sits outside the app
        // shell that normally consumes those insets.
        .windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState())
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      NyxSurfaceCard(
        modifier = Modifier
          .fillMaxWidth()
          .widthIn(max = 420.dp)
      ) {
        Column(
          modifier = Modifier.fillMaxWidth(),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Icon(
            imageVector = Icons.Rounded.Lock,
            // Decorative: the headline immediately below already says "Nyx is Locked", so a
            // description here made the lock screen announce the state twice.
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
          )
          Text(
            text = "Nyx is Locked",
            style = MaterialTheme.typography.headlineSmall
          )
          Text(
            text = "Unlock with your fingerprint or device screen lock to continue.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )

          if (errorText != null) {
            Text(
              text = errorText!!,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error,
              textAlign = TextAlign.Center
            )
          }

          Button(
            onClick = { launchBiometricPrompt(activity) },
            modifier = Modifier
              .fillMaxWidth()
              .testTag("lock_unlock_button")
          ) {
            Icon(
              Icons.Rounded.Fingerprint,
              contentDescription = null,
              modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.size(8.dp))
            Text("Unlock")
          }
        }
      }
    }
  }
}
