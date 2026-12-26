package com.nyx

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.nyx.core.domain.scheduling.AlarmScheduling
import com.nyx.core.sync.CloudSyncLifecycle
import com.nyx.core.sync.calendar.CalendarSyncScheduler
import com.nyx.system.NyxNotificationChannels
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class NyxApplication : Application(), Configuration.Provider {

  @Inject lateinit var alarmScheduling: AlarmScheduling
  @Inject lateinit var workerFactory: HiltWorkerFactory
  @Inject lateinit var cloudSyncLifecycle: CloudSyncLifecycle
  @Inject lateinit var calendarSyncScheduler: CalendarSyncScheduler

  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override val workManagerConfiguration: Configuration
    get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

  override fun onCreate() {
    super.onCreate()
    NyxNotificationChannels.ensureCreated(this)
    cloudSyncLifecycle.initialize()
    calendarSyncScheduler.schedulePeriodic()
    // Alarms are OS state, not app state: re-arm whatever storage says should be pending.
    applicationScope.launch { runCatching { alarmScheduling.reconcileAll() } }
  }
}
