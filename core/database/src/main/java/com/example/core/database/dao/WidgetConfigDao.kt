package com.example.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.example.core.database.entity.WidgetConfigEntity
import com.example.core.domain.model.WidgetType
import kotlinx.coroutines.flow.Flow

@Dao
interface WidgetConfigDao {
  @Query("SELECT * FROM widget_configs ORDER BY appWidgetId ASC")
  fun observeAllConfigs(): Flow<List<WidgetConfigEntity>>

  @Query("SELECT * FROM widget_configs WHERE appWidgetId = :appWidgetId LIMIT 1")
  fun observeConfig(appWidgetId: Int): Flow<WidgetConfigEntity?>

  @Query("SELECT * FROM widget_configs WHERE appWidgetId = :appWidgetId LIMIT 1")
  suspend fun getConfigOnce(appWidgetId: Int): WidgetConfigEntity?

  @Query("SELECT * FROM widget_configs WHERE widgetType = :type")
  suspend fun getConfigsByType(type: WidgetType): List<WidgetConfigEntity>

  @Upsert
  suspend fun upsertConfig(config: WidgetConfigEntity)

  @Query("DELETE FROM widget_configs WHERE appWidgetId = :appWidgetId")
  suspend fun deleteConfig(appWidgetId: Int)
}
