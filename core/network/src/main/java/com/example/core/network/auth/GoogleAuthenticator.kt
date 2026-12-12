package com.example.core.network.auth

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.example.core.network.CloudConfig
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import javax.inject.Inject

interface GoogleAuthenticator {
  /** Returns a Google ID token. The caller must pass an Activity context for system UI. */
  suspend fun getIdToken(activityContext: Context): String
  suspend fun clearCredentialState()
}

class CredentialManagerGoogleAuthenticator @Inject constructor(
  @dagger.hilt.android.qualifiers.ApplicationContext private val applicationContext: Context,
  private val config: CloudConfig
) : GoogleAuthenticator {
  override suspend fun getIdToken(activityContext: Context): String {
    val googleOption = GetGoogleIdOption.Builder()
      .setFilterByAuthorizedAccounts(false)
      .setAutoSelectEnabled(true)
      .setServerClientId(config.requireGoogleWebClientId())
      .build()
    val request = GetCredentialRequest.Builder().addCredentialOption(googleOption).build()
    val response = CredentialManager.create(activityContext).getCredential(activityContext, request)
    val credential = GoogleIdTokenCredential.createFrom(response.credential.data)
    return credential.idToken.takeIf { it.isNotBlank() }
      ?: throw SecurityException("Google did not return an ID token.")
  }

  override suspend fun clearCredentialState() {
    CredentialManager.create(applicationContext).clearCredentialState(ClearCredentialStateRequest())
  }
}
