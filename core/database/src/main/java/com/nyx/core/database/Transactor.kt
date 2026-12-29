package com.nyx.core.database

import androidx.room.withTransaction
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Runs a block of repository writes atomically.
 *
 * Keeping this behind an interface means callers outside this module (for example the assistant
 * repository committing a proposal) can group several repositories into one transaction without
 * taking a compile-time dependency on Room.
 */
interface Transactor {
  suspend fun <T> transaction(block: suspend () -> T): T
}

@Singleton
class RoomTransactor @Inject constructor(
  private val database: NyxDatabase
) : Transactor {
  override suspend fun <T> transaction(block: suspend () -> T): T =
    database.withTransaction { block() }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class TransactorModule {
  @Binds
  @Singleton
  abstract fun bindTransactor(impl: RoomTransactor): Transactor
}
