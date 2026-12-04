package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlin.math.abs

/**
 * Entscheidet, ob das Auto steht.
 *
 * Quellen: Tacho-Geschwindigkeit vom Auto (über Android Auto) und GPS vom Handy.
 * Sicher ausgelegt: Ohne frisches Signal oder bei Bewegung gilt "fährt".
 * Erst nach [STILL_HOLD_MS] durchgehendem Stillstand gilt "steht".
 */
object MotionState {
    private const val STILL_MPS = 0.8f          // unter ca. 3 km/h
    private const val STILL_HOLD_MS = 10_000L   // so lange muss das Auto stehen
    private const val CAR_FRESH_MS = 10_000L
    private const val GPS_FRESH_MS = 6_000L

    private val handler = Handler(Looper.getMainLooper())
    private var users = 0
    private var locationManager: LocationManager? = null
    private var appContext: Context? = null

    private var carSpeed = 0f
    private var carTime = 0L
    private var gpsSpeed = 0f
    private var gpsTime = 0L
    private var stillSince = 0L

    var parked = false
        private set
    var hasSignal = false
        private set

    private val listeners = mutableListOf<(Boolean) -> Unit>()

    private val gpsListener = LocationListener { loc ->
        if (loc.hasSpeed()) {
            gpsSpeed = loc.speed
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

    fun addListener(l: (Boolean) -> Unit) {
        listeners.add(l)
        l(parked)
    }

    fun removeListener(l: (Boolean) -> Unit) {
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
        carTime = 0L
        gpsTime = 0L
        stillSince = 0L
        hasSignal = false
        setParked(false)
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

    fun onCarSpeed(metersPerSecond: Float) {
        carSpeed = abs(metersPerSecond)
        carTime = SystemClock.elapsedRealtime()
        evaluate()
    }

    private fun evaluate() {
        val now = SystemClock.elapsedRealtime()
        val readings = ArrayList<Float>(2)
        if (carTime > 0 && now - carTime < CAR_FRESH_MS) readings.add(carSpeed)
        if (gpsTime > 0 && now - gpsTime < GPS_FRESH_MS) readings.add(gpsSpeed)
        hasSignal = readings.isNotEmpty()
        val still = readings.isNotEmpty() && readings.all { it < STILL_MPS }
        if (!still) {
            stillSince = 0L
            setParked(false)
            return
        }
        if (stillSince == 0L) stillSince = now
        setParked(now - stillSince >= STILL_HOLD_MS)
    }

    private fun setParked(value: Boolean) {
        if (parked == value) return
        parked = value
        for (l in listeners.toList()) l(value)
    }
}
