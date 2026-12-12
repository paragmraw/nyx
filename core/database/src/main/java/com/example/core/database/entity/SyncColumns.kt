package com.example.core.database.entity

import com.example.core.domain.model.SyncMetadata
import com.example.core.domain.model.SyncStatus

data class SyncColumns(
  val updatedAtMillis: Long = System.currentTimeMillis(),
  val syncVersion: Long = 1L,
  val syncStatus: SyncStatus = SyncStatus.PENDING_UPLOAD,
  val remoteId: String? = null,
  val isDeleted: Boolean = false,
  val deletedAtMillis: Long? = null
) {
  fun toDomain(): SyncMetadata = SyncMetadata(
    updatedAtMillis = updatedAtMillis,
    syncVersion = syncVersion,
    syncStatus = syncStatus,
    remoteId = remoteId,
    isDeleted = isDeleted,
    deletedAtMillis = deletedAtMillis
  )

  companion object {
    fun fromDomain(meta: SyncMetadata): SyncColumns = SyncColumns(
      updatedAtMillis = meta.updatedAtMillis,
      syncVersion = meta.syncVersion,
      syncStatus = meta.syncStatus,
      remoteId = meta.remoteId,
      isDeleted = meta.isDeleted,
      deletedAtMillis = meta.deletedAtMillis
    )
  }
}
