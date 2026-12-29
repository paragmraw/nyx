package com.nyx.core.database.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Offline assistant state.
 *
 * Sessions and memories are self-contained documents that are only ever read and written whole,
 * and their domain models are already `@Serializable`, so each row keeps the serialized document.
 * Without these tables every offline chat, staged proposal and saved memory lived only in a
 * `@Singleton` map and vanished on process death.
 */
@Entity(
  tableName = "assistant_sessions",
  indices = [Index("updatedAtMillis")]
)
data class AssistantSessionEntity(
  @PrimaryKey val id: String,
  val payloadJson: String,
  val updatedAtMillis: Long
)

@Entity(
  tableName = "assistant_memories",
  indices = [Index("updatedAtMillis")]
)
data class AssistantMemoryEntity(
  @PrimaryKey val id: String,
  val payloadJson: String,
  val updatedAtMillis: Long
)
