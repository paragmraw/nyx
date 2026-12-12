package com.example

import android.app.Application
import com.example.system.DaycraftNotificationChannels
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class MeridianApplication : Application() {
  override fun onCreate() {
    super.onCreate()
    DaycraftNotificationChannels.ensureCreated(this)
  }
}
