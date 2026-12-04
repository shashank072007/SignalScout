package com.signalscout.device

import android.annotation.SuppressLint
import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.gms.location.*
import com.signalscout.MainActivity
import com.signalscout.data.Point
import com.signalscout.data.ScoutRepository
import kotlinx.coroutines.flow.MutableStateFlow

class JourneyService : Service() {
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private var previousRegion: Point? = null
    private var destination: Point? = null
    private var tracking = false
    private val updates = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            if (!hasLocation(this@JourneyService)) {
                stopSelf()
                return
            }
            val fix = result.lastLocation ?: return
            if (fix.ageMillis() !in 0..15_000) return
            position.value = fix
            val here = fix.point()
            val pref = ScoutRepository.get(this@JourneyService).settings.read()
            if (!pref.auto || !fix.hasAccuracy() || fix.accuracy > 100) return
            val target = destination
            val distance = target?.distance(here) ?: 0.0
            // Prioritize a point ahead toward the selected destination when it is known.
            val factor = if (distance > 0) (2.0 / distance).coerceAtMost(1.0) else 0.0
            val lookahead = if (target == null) here else Point(
                here.lat + (target.lat - here.lat) * factor,
                here.lon + (target.lon - here.lon) * factor,
            )
            if (previousRegion?.distance(lookahead)?.let { it < 1.5 } == true) return
            previousRegion = lookahead
            ScoutWork.preload(this@JourneyService, lookahead, demo = false, manual = false)
        }
    }

    private fun buildNotification(): Notification {
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), pendingFlags)
        val stop = PendingIntent.getService(this, 2, Intent(this, JourneyService::class.java).setAction("stop"), pendingFlags)
        val text = if (destination != null) "Preparing connectivity along your route" else "Preparing nearby connectivity data"
        return NotificationCompat.Builder(this, "journey")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Journey Protection active")
            .setContentText(text)
            .setOngoing(true).setContentIntent(open)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stop).build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || !hasLocation(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val nextDestination = if (intent?.hasExtra("lat") == true) {
            Point(intent.getDoubleExtra("lat", 0.0), intent.getDoubleExtra("lon", 0.0))
        } else null
        if (destination != nextDestination) previousRegion = null
        destination = nextDestination
        if (tracking) {
            getSystemService(NotificationManager::class.java)?.notify(10, buildNotification())
            return START_NOT_STICKY
        }
        try {
            val manager = getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel("journey", "Journey Protection", NotificationManager.IMPORTANCE_LOW))
            ServiceCompat.startForeground(this, 10, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            fused.requestLocationUpdates(trackingRequest(precise = true), updates, Looper.getMainLooper())
                .addOnFailureListener { stopSelf() }
            tracking = true
            active.value = true
        } catch (_: RuntimeException) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        fused.removeLocationUpdates(updates)
        active.value = false
        position.value = null
        super.onDestroy()
    }

    companion object {
        val active = MutableStateFlow(false)
        val position = MutableStateFlow<Location?>(null)
    }
}
