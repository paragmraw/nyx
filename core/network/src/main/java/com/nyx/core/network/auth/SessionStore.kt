package com.nyx.core.network.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nyx.core.network.api.AuthResponse
import com.nyx.core.network.api.CloudUser
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Public session metadata. Access and refresh tokens deliberately do not appear in this type. */
data class CloudSession(
  val user: CloudUser,
  val expiresAtMillis: Long
)

/** Token snapshot for network internals. Its toString is redacted to prevent accidental logging. */
class StoredTokens(
  val accessToken: String,
  val refreshToken: String,
  val expiresAtMillis: Long,
  val user: CloudUser
) {
  fun isExpiring(nowMillis: Long, skewMillis: Long = 30_000): Boolean =
    expiresAtMillis <= nowMillis + skewMillis

  override fun toString(): String = "StoredTokens(user=${user.id}, access=[REDACTED], refresh=[REDACTED])"
}

interface SessionStore {
  val session: StateFlow<CloudSession?>
  suspend fun readTokens(): StoredTokens?
  suspend fun save(response: AuthResponse)
  suspend fun clear()
}

/**
 * EncryptedSharedPreferences backed by an Android Keystore AES256-GCM master key.
 * There is intentionally no plaintext fallback if secure storage is unavailable.
 */
@Singleton
class EncryptedSessionStore @Inject constructor(
  @ApplicationContext private val context: Context
) : SessionStore {
  private val mutableSession = MutableStateFlow<CloudSession?>(null)
  override val session: StateFlow<CloudSession?> = mutableSession.asStateFlow()
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  private val preferences: SharedPreferences by lazy {
    val masterKey = MasterKey.Builder(context)
      .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
      .build()
    EncryptedSharedPreferences.create(
      context,
      FILE_NAME,
      masterKey,
      EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
      EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
  }

  init {
    scope.launch {
      try {
        mutableSession.value = readTokens()?.toSession()
      } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // A corrupted/unavailable Keystore must not crash app startup or expose a plaintext fallback.
        mutableSession.value = null
      }
    }
  }

  override suspend fun readTokens(): StoredTokens? = withContext(Dispatchers.IO) {
    val access = preferences.getString(KEY_ACCESS, null) ?: return@withContext null
    val refresh = preferences.getString(KEY_REFRESH, null) ?: return@withContext null
    val userId = preferences.getString(KEY_USER_ID, null) ?: return@withContext null
    // Sessions written by the removed Google flow have no username. Treat them as signed out
    // instead of restoring a token pair for an account the app can no longer display.
    val username = preferences.getString(KEY_USERNAME, null) ?: return@withContext null
    StoredTokens(
      accessToken = access,
      refreshToken = refresh,
      expiresAtMillis = preferences.getLong(KEY_EXPIRES_AT, 0L),
      user = CloudUser(
        id = userId,
        username = username,
        displayName = preferences.getString(KEY_DISPLAY_NAME, null).orEmpty()
      )
    )
  }

  override suspend fun save(response: AuthResponse) {
    val expiresAt = System.currentTimeMillis() + response.expiresIn.coerceAtLeast(0L) * 1_000L
    withContext(Dispatchers.IO) {
      val success = preferences.edit()
        .putString(KEY_ACCESS, response.accessToken)
        .putString(KEY_REFRESH, response.refreshToken)
        .putLong(KEY_EXPIRES_AT, expiresAt)
        .putString(KEY_USER_ID, response.user.id)
        .putString(KEY_USERNAME, response.user.username)
        .putString(KEY_DISPLAY_NAME, response.user.displayName)
        .commit()
      if (!success) throw SecurityException("Secure cloud session storage could not be written.")
    }
    mutableSession.value = CloudSession(response.user, expiresAt)
  }

  override suspend fun clear() {
    val cleared = withContext(Dispatchers.IO) { preferences.edit().clear().commit() }
    if (!cleared) throw SecurityException("Secure cloud session storage could not be cleared.")
    mutableSession.value = null
  }

  private fun StoredTokens.toSession() = CloudSession(user, expiresAtMillis)

  private companion object {
    const val FILE_NAME = "nyx_secure_session"
    const val KEY_ACCESS = "access"
    const val KEY_REFRESH = "refresh"
    const val KEY_EXPIRES_AT = "expires_at"
    const val KEY_USER_ID = "user_id"
    const val KEY_USERNAME = "username"
    const val KEY_DISPLAY_NAME = "display_name"
  }
}
