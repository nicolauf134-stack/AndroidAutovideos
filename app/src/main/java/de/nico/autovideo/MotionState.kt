package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat

/**
 * Entscheidet anhand des GPS vom Handy, ob das Auto steht.
 * Sicher ausgelegt: Ohne frisches Signal oder bei Bewegung gilt "fährt".
 * Erst nach [STILL_HOLD_MS] durchgehendem Stillstand gilt "steht".
 */
object MotionState {
    private const val STILL_MPS = 1.5f          // unter ca. 5 km/h
    private const val STILL_HOLD_MS = 5_000L    // so lange muss das Auto stehen
    private const val GPS_FRESH_MS = 5_000L

    private val handler = Handler(Looper.getMainLooper())
    private var users = 0
    private var locationManager: LocationManager? = null
    private var appContext: Context? = null

    private var lastLocation: Location? = null
    private var gpsSpeed = 0f
    private var gpsTime = 0L
    private var stillSince = 0L

    var parked = false
        private set
    var hasSignal = false
        private set

    private val listeners = mutableListOf<() -> Unit>()

    private val gpsListener = LocationListener { loc ->
        val prev = lastLocation
        val speed: Float? = when {
            loc.hasSpeed() -> loc.speed
            prev != null -> {
                val dt = (loc.elapsedRealtimeNanos - prev.elapsedRealtimeNanos) / 1_000_000_000f
                if (dt > 0f) loc.distanceTo(prev) / dt else null
            }
            else -> null
        }
        lastLocation = loc
        if (speed != null) {
            gpsSpeed = speed
            gpsTime = SystemClock.elapsedRealtime()
            evaluate()
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            evaluate()
            handler.postDelayed(this, 1_000)
        }
    }

    fun addListener(l: () -> Unit) {
        listeners.add(l)
        l()
    }

    fun removeListener(l: () -> Unit) {
        listeners.remove(l)
    }

    fun acquire(context: Context) {
        users++
        if (users > 1) return
        appContext = context.applicationContext
        startGps()
        handler.post(tick)
    }

    fun release() {
        if (users == 0) return
        users--
        if (users > 0) return
        handler.removeCallbacks(tick)
        try {
            locationManager?.removeUpdates(gpsListener)
        } catch (e: Exception) {
        }
        locationManager = null
        lastLocation = null
        gpsTime = 0L
        stillSince = 0L
        parked = false
        hasSignal = false
    }

    /** Nach dem Erteilen der Standort-Berechtigung erneut versuchen. */
    fun retryGps(context: Context) {
        if (appContext == null) appContext = context.applicationContext
        if (users > 0 && locationManager == null) startGps()
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        val c = appContext ?: return
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) return
        val lm = c.getSystemService(LocationManager::class.java) ?: return
        try {
            lm.requestLocationUpdates(
                LocationManager.GPS_PROVIDER, 1_000L, 0f, gpsListener, Looper.getMainLooper()
            )
            locationManager = lm
        } catch (e: Exception) {
        }
    }

    private fun evaluate() {
        if (locationManager == null) retryGps(appContext ?: return)
        val now = SystemClock.elapsedRealtime()
        val fresh = gpsTime > 0 && now - gpsTime < GPS_FRESH_MS
        val still = fresh && gpsSpeed < STILL_MPS
        if (!still) {
            stillSince = 0L
        } else if (stillSince == 0L) {
            stillSince = now
        }
        val newParked = still && now - stillSince >= STILL_HOLD_MS
        if (newParked != parked || fresh != hasSignal) {
            parked = newParked
            hasSignal = fresh
            for (l in listeners.toList()) l()
        }
    }
}
