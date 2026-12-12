package com.example.core.sync

import com.example.core.network.api.PushChange
import kotlinx.serialization.json.JsonObject

data class LocalChange(
  val change: PushChange,
  val contentHash: String
)

data class SyncConflict(
  val accountId: String,
  val entityType: String,
  val entityId: String,
  val detectedAtMillis: Long,
  val localPayload: JsonObject,
  val remotePayload: JsonObject
)

data class ApplySummary(
  val appliedRemoteChanges: Int = 0,
  val localWinners: List<LocalChange> = emptyList()
)

sealed interface ConflictDecision {
  data class RetryLocal(val change: LocalChange) : ConflictDecision
  data object RemoteApplied : ConflictDecision
}

interface SyncLocalStore {
  suspend fun pendingChanges(accountId: String): List<LocalChange>
  suspend fun markApplied(accountId: String, change: LocalChange, serverVersion: Long)
  suspend fun resolveConflict(
    accountId: String,
    local: LocalChange,
    remote: com.example.core.network.api.RemoteChange
  ): ConflictDecision
  suspend fun applyRemoteChanges(
    accountId: String,
    changes: List<com.example.core.network.api.RemoteChange>,
    nextCursor: Long
  ): ApplySummary
  suspend fun cursor(accountId: String): Long
  suspend fun conflicts(accountId: String): List<SyncConflict>
}
