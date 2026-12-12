package com.example.ui

import android.os.Build
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.example.core.designsystem.components.MeridianSurfaceCard

@Composable
fun BiometricLockGate(
  isLockEnabled: Boolean,
  content: @Composable () -> Unit
) {
  var isUnlocked by remember(isLockEnabled) { mutableStateOf(!isLockEnabled) }
  if (!isLockEnabled || isUnlocked) {
    content()
    return
  }

  val context = LocalContext.current
  val activity = context as? FragmentActivity
  var pinInput by remember { mutableStateOf("") }
  var errorText by remember { mutableStateOf<String?>(null) }

  val canUseBiometric = remember(context) {
    val bm = BiometricManager.from(context)
    val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
    } else {
      BiometricManager.Authenticators.BIOMETRIC_WEAK
    }
    bm.canAuthenticate(authenticators) == BiometricManager.BIOMETRIC_SUCCESS
  }

  fun launchBiometricPrompt() {
    if (activity == null || !canUseBiometric) return
    val executor = ContextCompat.getMainExecutor(activity)
    val prompt = BiometricPrompt(
      activity,
      executor,
      object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
          isUnlocked = true
        }

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
          errorText = errString.toString()
        }

        override fun onAuthenticationFailed() {
          errorText = "Authentication not recognized. Try again or use PIN."
        }
      }
    )

    val builder = BiometricPrompt.PromptInfo.Builder()
      .setTitle("Unlock Daycraft")
      .setSubtitle("Authenticate to access your tasks, notes, and focus workspace")

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      builder.setAllowedAuthenticators(
        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
      )
    } else {
      builder.setNegativeButtonText("Use PIN")
    }
    runCatching { prompt.authenticate(builder.build()) }
  }

  LaunchedEffect(canUseBiometric) {
    if (canUseBiometric) launchBiometricPrompt()
  }

  Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      MeridianSurfaceCard(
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
            contentDescription = "Daycraft locked",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(48.dp)
          )
          Text(
            text = "Daycraft is Locked",
            style = MaterialTheme.typography.headlineSmall
          )
          Text(
            text = "Verify with biometrics or enter your 4-digit PIN (default 1234).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
          )

          OutlinedTextField(
            value = pinInput,
            onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinInput = it; errorText = null },
            label = { Text("PIN Code") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("lock_pin_input")
          )

          if (errorText != null) {
            Text(
              text = errorText!!,
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.error
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            if (canUseBiometric) {
              OutlinedButton(
                onClick = { launchBiometricPrompt() },
                modifier = Modifier
                  .weight(1f)
                  .testTag("lock_biometric_button")
              ) {
                Icon(Icons.Rounded.Fingerprint, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text("Biometric")
              }
            }
            Button(
              onClick = {
                val savedPin = context.getSharedPreferences("daycraft_lock", 0)
                  .getString("pin_code", "1234") ?: "1234"
                if (pinInput == savedPin) {
                  isUnlocked = true
                } else {
                  errorText = "Incorrect PIN. Default PIN is 1234."
                }
              },
              modifier = Modifier
                .weight(1f)
                .testTag("lock_unlock_button")
            ) {
              Text("Unlock")
            }
          }
          Spacer(Modifier.height(4.dp))
        }
      }
    }
  }
}
