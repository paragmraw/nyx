package com.example.core.domain.repository

import com.example.core.domain.model.FocusWidgetSnapshot
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory bridge between the focus timer (writer) and the home-screen widget (reader).
 *
 * Deliberately in-memory: the focus session itself does not survive process death today, so
 * persisting this snapshot would create a widget claiming a session is running after a restart.
 */
@Singleton
class FocusWidgetSnapshotStore @Inject constructor() {

  private val _snapshot = MutableStateFlow(FocusWidgetSnapshot())
  val snapshot: StateFlow<FocusWidgetSnapshot> = _snapshot.asStateFlow()

  fun update(value: FocusWidgetSnapshot) {
    _snapshot.value = value
  }
}
