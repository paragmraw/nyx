package com.example.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.R
import com.example.core.domain.model.GeofenceTransition
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationServices
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeofenceManager @Inject constructor(
  @ApplicationContext private val context: Context
) {
  private val client by lazy { LocationServices.getGeofencingClient(context) }

  @SuppressLint("MissingPermission")
  fun registerGeofence(
    requestId: String,
    latitude: Double,
    longitude: Double,
    radiusMeters: Float,
    transition: GeofenceTransition
  ): Boolean {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
      return false
    }
    val transitionMask = when (transition) {
      GeofenceTransition.ARRIVE -> Geofence.GEOFENCE_TRANSITION_ENTER
      GeofenceTransition.LEAVE -> Geofence.GEOFENCE_TRANSITION_EXIT
      GeofenceTransition.BOTH -> Geofence.GEOFENCE_TRANSITION_ENTER or Geofence.GEOFENCE_TRANSITION_EXIT
    }
    val geofence = Geofence.Builder()
      .setRequestId(requestId)
      .setCircularRegion(latitude, longitude, radiusMeters.coerceIn(50f, 2000f))
      .setExpirationDuration(Geofence.NEVER_EXPIRE)
      .setTransitionTypes(transitionMask)
      .build()

    val request = GeofencingRequest.Builder()
      .setInitialTrigger(GeofencingRequest.INITIAL_TRIGGER_ENTER)
      .addGeofence(geofence)
      .build()

    val intent = Intent(context, GeofenceBroadcastReceiver::class.java)
    val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
    } else PendingIntent.FLAG_UPDATE_CURRENT
    val pendingIntent = PendingIntent.getBroadcast(context, requestId.hashCode(), intent, flags)
    client.addGeofences(request, pendingIntent)
    return true
  }

  fun removeGeofence(requestId: String) {
    client.removeGeofences(listOf(requestId))
  }
}

class GeofenceBroadcastReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val event = GeofencingEvent.fromIntent(intent) ?: return
    if (event.hasError()) return
    val transitionLabel = when (event.geofenceTransition) {
      Geofence.GEOFENCE_TRANSITION_ENTER -> "Arrived at location"
      Geofence.GEOFENCE_TRANSITION_EXIT -> "Left location"
      else -> "Location reminder triggered"
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    DaycraftNotificationChannels.ensureCreated(context)
    event.triggeringGeofences?.forEach { fence ->
      val notification = NotificationCompat.Builder(context, DaycraftNotificationChannels.CHANNEL_REMINDERS)
        .setSmallIcon(R.mipmap.ic_launcher)
        .setContentTitle(transitionLabel)
        .setContentText("Location task reminder: ${fence.requestId}")
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .build()
      NotificationManagerCompat.from(context).notify(fence.requestId.hashCode(), notification)
    }
  }
}
