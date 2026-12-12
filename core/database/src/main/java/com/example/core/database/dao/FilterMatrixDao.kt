package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.example.core.database.entity.CustomFilterEntity
import com.example.core.database.entity.EisenhowerMatrixViewEntity
import com.example.core.database.entity.MatrixQuadrantConfigEntity
import com.example.core.database.entity.MatrixViewWithQuadrants
import kotlinx.coroutines.flow.Flow

@Dao
interface FilterMatrixDao {
  @Query("SELECT * FROM custom_filters WHERE isDeleted = 0 ORDER BY sortOrder ASC, name ASC")
  fun observeCustomFilters(): Flow<List<CustomFilterEntity>>

  @Upsert
  suspend fun upsertCustomFilter(filter: CustomFilterEntity)

  @Query("DELETE FROM custom_filters WHERE id = :filterId")
  suspend fun deleteCustomFilter(filterId: String)

  @Transaction
  @Query("SELECT * FROM eisenhower_matrix_views WHERE isDeleted = 0 ORDER BY isDefault DESC, sortOrder ASC")
  fun observeMatrixViews(): Flow<List<MatrixViewWithQuadrants>>

  @Upsert
  suspend fun upsertMatrixView(view: EisenhowerMatrixViewEntity)

  @Upsert
  suspend fun upsertQuadrantConfigs(configs: List<MatrixQuadrantConfigEntity>)

  @Upsert
  suspend fun upsertQuadrantConfig(config: MatrixQuadrantConfigEntity)

  @Query("DELETE FROM eisenhower_matrix_views WHERE id = :viewId")
  suspend fun deleteMatrixView(viewId: String)
}
