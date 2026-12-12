package com.example

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.example.core.domain.scheduling.AlarmScheduling
import com.example.core.sync.CloudSyncLifecycle
import com.example.system.DaycraftNotificationChannels
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class MeridianApplication : Application(), Configuration.Provider {

  @Inject lateinit var alarmScheduling: AlarmScheduling
  @Inject lateinit var workerFactory: HiltWorkerFactory
  @Inject lateinit var cloudSyncLifecycle: CloudSyncLifecycle

  private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  override val workManagerConfiguration: Configuration
    get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

  override fun onCreate() {
    super.onCreate()
    DaycraftNotificationChannels.ensureCreated(this)
    cloudSyncLifecycle.initialize()
    // Alarms are OS state, not app state: re-arm whatever storage says should be pending.
    applicationScope.launch { runCatching { alarmScheduling.reconcileAll() } }
  }
}
