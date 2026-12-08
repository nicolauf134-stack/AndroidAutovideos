package de.nico.autovideo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.IBinder
import androidx.car.app.connection.CarConnection
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer

/**
 * Hintergrund-Dienst "Klang für alle Apps".
 * Fängt die Audio-Sitzungen anderer Apps (z. B. Spotify) ab und legt die Klang-Effekte
 * darauf. Optional nur, solange Android Auto verbunden ist.
 */
class GlobalFxService : Service() {

    private var carType: LiveData<Int>? = null
    private var carConnected = false

    private val carObserver = Observer<Int> { type ->
        carConnected = type == CarConnection.CONNECTION_TYPE_PROJECTION
        updateGate()
    }

    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            handleSessionIntent(context, intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        startInForeground()
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        try {
            ContextCompat.registerReceiver(this, sessionReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } catch (e: Exception) {}
        AudioFx.setGlobal(this, true)
        try {
            val live = CarConnection(this).type
            carType = live
            live.observeForever(carObserver)
        } catch (e: Exception) {}
        updateGate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateGate()
        return START_STICKY
    }

    override fun onDestroy() {
        instance = null
        try { unregisterReceiver(sessionReceiver) } catch (e: Exception) {}
        try { carType?.removeObserver(carObserver) } catch (e: Exception) {}
        AudioFx.setGlobal(this, false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    fun updateGate() {
        val open = !AudioFx.aaOnly(this) || carConnected
        AudioFx.setGate(open)
        val apps = AudioFx.foreignSessionCount()
        val text = when {
            !open -> "Wartet auf Android Auto"
            apps > 0 -> "Aktiv – wirkt gerade auf $apps App(s)"
            else -> "Aktiv – startet, sobald z. B. Spotify spielt"
        }
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, buildNotification(text))
        } catch (e: Exception) {}
    }

    private fun startInForeground() {
        val n = buildNotification("Klang für alle Apps")
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, n, type)
        } catch (e: Exception) {
            stopSelf()
        }
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm != null && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Klang für alle Apps", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("AutoVideo Klang")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "global_fx"
        private const val NOTIF_ID = 4711

        @Volatile
        var instance: GlobalFxService? = null

        fun handleSessionIntent(context: Context, intent: Intent) {
            val session = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR_BAD_VALUE)
            if (session <= 0) return
            when (intent.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> AudioFx.addSession(context, session)
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> AudioFx.removeSession(session)
            }
            instance?.updateGate()
        }

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, GlobalFxService::class.java))
            } catch (e: Exception) {}
        }

        fun stop(context: Context) {
            try { context.stopService(Intent(context, GlobalFxService::class.java)) } catch (e: Exception) {}
        }

        fun refresh() {
            instance?.updateGate()
        }
    }
}

/** Empfängt die Freigabe-Meldungen anderer Apps auch, wenn AutoVideo gerade nicht offen ist. */
class FxSessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!AudioFx.globalWanted(context)) return
        if (GlobalFxService.instance == null) GlobalFxService.start(context)
        GlobalFxService.handleSessionIntent(context, intent)
    }
}
