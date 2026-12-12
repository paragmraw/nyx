package com.example.core.sync

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** Stable random installation ID used only to identify the origin of sync/WS changes. */
@Singleton
class SyncIdentityStore @Inject constructor(
  @ApplicationContext context: Context
) {
  private val preferences = context.getSharedPreferences("daycraft_sync_identity", Context.MODE_PRIVATE)

  val clientId: String
    get() {
      preferences.getString(KEY_CLIENT_ID, null)?.let { return it }
      synchronized(this) {
        preferences.getString(KEY_CLIENT_ID, null)?.let { return it }
        return UUID.randomUUID().toString().also { generated ->
          if (!preferences.edit().putString(KEY_CLIENT_ID, generated).commit()) {
            throw IllegalStateException("Could not persist the Daycraft sync client ID.")
          }
        }
      }
    }

  /** Prevents a different Google account from merging this installation's Room data. */
  fun claimAccount(accountId: String): Boolean = synchronized(this) {
    val existing = preferences.getString(KEY_ACCOUNT_ID, null)
    if (existing != null) return@synchronized existing == accountId
    preferences.edit().putString(KEY_ACCOUNT_ID, accountId).commit()
  }

  private companion object {
    const val KEY_CLIENT_ID = "client_id"
    const val KEY_ACCOUNT_ID = "account_id"
  }
}
