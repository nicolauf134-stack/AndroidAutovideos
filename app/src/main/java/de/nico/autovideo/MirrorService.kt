package de.nico.autovideo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import android.view.Surface
import android.widget.Toast

/**
 * Spiegelt den Handy-Bildschirm. Das Bild landet auf einer Fläche in der App,
 * die im Auto angezeigt wird. Bedienen geht weiter am Handy.
 */
class MirrorService : Service() {

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val ACTION_STOP = "de.nico.autovideo.MIRROR_STOP"
        private const val CHANNEL = "mirror"

        private var projection: MediaProjection? = null
        private var vd: VirtualDisplay? = null
        private var surface: Surface? = null

        var width = 0
            private set
        var height = 0
            private set
        val running: Boolean get() = projection != null

        /** Wird gerufen, wenn das Spiegeln startet, endet oder sich die Größe ändert. */
        var listener: (() -> Unit)? = null

        fun attach(s: Surface?) {
            surface = s
            try {
                vd?.surface = s
            } catch (e: Exception) {
            }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, MirrorService::class.java))
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var displayListener: DisplayManager.DisplayListener? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            cleanup()
            stopSelf()
            return START_NOT_STICKY
        }
        val data = dataOf(intent)
        if (data == null) {
            if (projection == null) stopSelf()
            return START_NOT_STICKY
        }
        // Muss vor getMediaProjection laufen (Pflicht ab Android 14)
        startFg()
        if (projection != null) return START_NOT_STICKY
        try {
            val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val p = mpm.getMediaProjection(code, data)
            if (p == null) {
                stopSelf()
                return START_NOT_STICKY
            }
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post {
                        cleanup()
                        stopSelf()
                    }
                }
            }, handler)
            projection = p
            val m = metrics()
            width = m[0]
            height = m[1]
            vd = p.createVirtualDisplay(
                "AutoVideoSpiegel", m[0], m[1], m[2],
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler
            )
            watchRotation()
            listener?.invoke()
        } catch (e: Exception) {
            Toast.makeText(this, "Spiegeln nicht möglich: ${e.message}", Toast.LENGTH_LONG).show()
            cleanup()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun dataOf(i: Intent?): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else i?.getParcelableExtra(EXTRA_DATA)

    /** Größe des Handy-Bildschirms, auf max. 1280 Pixel verkleinert. */
    @Suppress("DEPRECATION")
    private fun metrics(): IntArray {
        val dm = getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(Display.DEFAULT_DISPLAY)
        val m = DisplayMetrics()
        d.getRealMetrics(m)
        var w = m.widthPixels
        var h = m.heightPixels
        val scale = 1280f / maxOf(w, h)
        if (scale < 1f) {
            w = (w * scale).toInt()
            h = (h * scale).toInt()
        }
        return intArrayOf(w and 1.inv(), h and 1.inv(), m.densityDpi)
    }

    private fun watchRotation() {
        val dm = getSystemService(DisplayManager::class.java)
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY || vd == null) return
                val m = metrics()
                if (m[0] != width || m[1] != height) {
                    width = m[0]
                    height = m[1]
                    try {
                        vd?.resize(m[0], m[1], m[2])
                    } catch (e: Exception) {
                    }
                    listener?.invoke()
                }
            }
        }
        dm.registerDisplayListener(l, handler)
        displayListener = l
    }

    private fun startFg() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Bildschirm spiegeln", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, MirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("AutoVideo spiegelt den Bildschirm")
            .setContentText("Tippen zum Beenden")
            .setContentIntent(stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(7, n)
        }
    }

    private fun cleanup() {
        displayListener?.let {
            try {
                getSystemService(DisplayManager::class.java).unregisterDisplayListener(it)
            } catch (e: Exception) {
            }
        }
        displayListener = null
        try {
            vd?.release()
        } catch (e: Exception) {
        }
        vd = null
        val p = projection
        projection = null
        try {
            p?.stop()
        } catch (e: Exception) {
        }
        listener?.invoke()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }
}
