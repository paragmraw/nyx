package com.example

import android.app.Application
import com.example.core.domain.scheduling.AlarmScheduling
import com.example.system.DaycraftNotificationChannels
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class MeridianApplication : Application() {

  @Inject lateinit var alarmScheduling: AlarmScheduling

  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override fun onCreate() {
    super.onCreate()
    DaycraftNotificationChannels.ensureCreated(this)
    // Alarms are OS state, not app state: re-arm whatever storage says should be pending.
    applicationScope.launch { runCatching { alarmScheduling.reconcileAll() } }
  }
}
