package com.example.core.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class SyncStatus {
  SYNCED,
  PENDING_UPLOAD,
  PENDING_DELETE,
  CONFLICT
}

@Serializable
data class SyncMetadata(
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val syncVersion: Long = 1L,
  val syncStatus: SyncStatus = SyncStatus.PENDING_UPLOAD,
  val remoteId: String? = null,
  val isDeleted: Boolean = false,
  val deletedAtMillis: Long? = null
)
