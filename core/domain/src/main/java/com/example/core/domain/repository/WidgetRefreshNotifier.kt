package com.example.core.domain.repository

/**
 * Decoupled hook notified whenever Room data changes so Glance home screen widgets
 * refresh reactively without creating circular Gradle module dependencies.
 */
interface WidgetRefreshNotifier {
  fun notifyDataChanged(scope: String = "ALL")
}
