package com.example.system

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.core.designsystem.theme.MeridianTheme
import com.example.core.domain.model.AppThemeMode

class FullScreenAlarmActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
      setShowWhenLocked(true)
      setTurnScreenOn(true)
    } else {
      @Suppress("DEPRECATION")
      window.addFlags(
        WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
          WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
      )
    }

    val reminderId = intent.getStringExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID).orEmpty()
    val taskId = intent.getStringExtra(ReminderBroadcastReceiver.EXTRA_TASK_ID).orEmpty()
    val taskTitle = intent.getStringExtra(ReminderBroadcastReceiver.EXTRA_TASK_TITLE) ?: "Critical Deadline"

    setContent {
      MeridianTheme(themeMode = AppThemeMode.AMOLED_DARK) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          Column(
            modifier = Modifier
              .fillMaxSize()
              .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
          ) {
            Icon(
              imageVector = Icons.Rounded.Alarm,
              contentDescription = "Deadline alarm",
              tint = MaterialTheme.colorScheme.error,
              modifier = Modifier.size(72.dp)
            )
            Spacer(Modifier.height(24.dp))
            Text(
              text = "DAYCRAFT CRITICAL ALARM",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.error
            )
            Spacer(Modifier.height(12.dp))
            Text(
              text = taskTitle,
              style = MaterialTheme.typography.headlineLarge,
              textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(40.dp))
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
              OutlinedButton(
                onClick = {
                  sendBroadcast(Intent(this@FullScreenAlarmActivity, ReminderBroadcastReceiver::class.java).apply {
                    action = ReminderBroadcastReceiver.ACTION_SNOOZE_TASK
                    putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID, reminderId)
                    putExtra(ReminderBroadcastReceiver.EXTRA_TASK_ID, taskId)
                    putExtra(ReminderBroadcastReceiver.EXTRA_TASK_TITLE, taskTitle)
                    putExtra(ReminderBroadcastReceiver.EXTRA_SNOOZE_MINUTES, 15)
                  })
                  finish()
                },
                modifier = Modifier.weight(1f)
              ) { Text("Snooze 15m") }

              Button(
                onClick = {
                  sendBroadcast(Intent(this@FullScreenAlarmActivity, ReminderBroadcastReceiver::class.java).apply {
                    action = ReminderBroadcastReceiver.ACTION_COMPLETE_TASK
                    putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID, reminderId)
                    putExtra(ReminderBroadcastReceiver.EXTRA_TASK_ID, taskId)
                  })
                  finish()
                },
                modifier = Modifier.weight(1f)
              ) { Text("Mark Done") }
            }
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = {
              sendBroadcast(Intent(this@FullScreenAlarmActivity, ReminderBroadcastReceiver::class.java).apply {
                action = ReminderBroadcastReceiver.ACTION_DISMISS_NAGGING
                putExtra(ReminderBroadcastReceiver.EXTRA_REMINDER_ID, reminderId)
                putExtra(ReminderBroadcastReceiver.EXTRA_TASK_ID, taskId)
              })
              finish()
            }) { Text("Dismiss Alarm") }
          }
        }
      }
    }
  }
}
