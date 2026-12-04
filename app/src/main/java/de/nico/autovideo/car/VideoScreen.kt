package de.nico.autovideo.car

import android.app.Presentation
import android.content.ComponentName
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import de.nico.autovideo.MainActivity
import de.nico.autovideo.MotionState
import de.nico.autovideo.PlaybackService
import de.nico.autovideo.PlayerHolder

/**
 * Video-Bildschirm im Auto.
 * Das Bild wird nur gezeigt, wenn das Auto steht. Während der Fahrt ist das Bild
 * schwarz, der Ton läuft weiter.
 */
@OptIn(UnstableApi::class)
class VideoScreen(carContext: CarContext) : Screen(carContext), DefaultLifecycleObserver {

    private val player = PlayerHolder.get(carContext)
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var root: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var overlay: TextView? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var speedRegistered = false

    private val parkedListener: (Boolean) -> Unit = {
        applyState()
        invalidate()
    }

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val raw = speed.rawSpeedMetersPerSecond
        val value = if (raw.status == CarValue.STATUS_SUCCESS) raw.value else null
        if (value != null) MotionState.onCarSpeed(value)
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            invalidate()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            invalidate()
        }
    }

    private val surfaceCallback = object : SurfaceCallback {
        override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
            releaseSurface()
            val surface = surfaceContainer.surface ?: return
            surfaceWidth = surfaceContainer.width
            surfaceHeight = surfaceContainer.height
            try {
                val dm = carContext.getSystemService(DisplayManager::class.java)
                val vd = dm.createVirtualDisplay(
                    "AutoVideo", surfaceWidth, surfaceHeight, surfaceContainer.dpi, surface, 0
                )
                virtualDisplay = vd
                val pres = Presentation(carContext, vd.display)
                val ctx = pres.context

                val frame = FrameLayout(ctx)
                frame.setBackgroundColor(Color.BLACK)

                val pv = PlayerView(ctx)
                pv.useController = false
                pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                pv.setShutterBackgroundColor(Color.BLACK)
                frame.addView(
                    pv, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )

                val tv = TextView(ctx)
                tv.setTextColor(Color.WHITE)
                tv.textSize = 22f
                tv.gravity = Gravity.CENTER
                tv.setPadding(48, 48, 48, 48)
                tv.setBackgroundColor(Color.BLACK)
                frame.addView(
                    tv, FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )

                pres.setContentView(frame)
                pres.show()
                presentation = pres
                root = frame
                playerView = pv
                overlay = tv
                applyState()
            } catch (e: Exception) {
                releaseSurface()
            }
        }

        override fun onVisibleAreaChanged(visibleArea: Rect) {
            val r = root ?: return
            if (visibleArea.isEmpty) return
            r.setPadding(
                visibleArea.left,
                visibleArea.top,
                (surfaceWidth - visibleArea.right).coerceAtLeast(0),
                (surfaceHeight - visibleArea.bottom).coerceAtLeast(0)
            )
        }

        override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
            releaseSurface()
        }
    }

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreate(owner: LifecycleOwner) {
        carContext.getCarService(AppManager::class.java).setSurfaceCallback(surfaceCallback)
        MotionState.acquire(carContext)
        MotionState.addListener(parkedListener)
        startSpeed()
        player.addListener(playerListener)
        val token = SessionToken(carContext, ComponentName(carContext, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(carContext, token).buildAsync()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        player.removeListener(playerListener)
        MotionState.removeListener(parkedListener)
        stopSpeed()
        MotionState.release()
        releaseSurface()
        try {
            carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
        } catch (e: Exception) {
        }
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    private fun startSpeed() {
        val perm = MainActivity.CAR_SPEED
        if (ContextCompat.checkSelfPermission(carContext, perm) == PackageManager.PERMISSION_GRANTED) {
            registerSpeed()
            return
        }
        try {
            carContext.requestPermissions(listOf(perm)) { granted, _ ->
                if (granted.contains(perm)) registerSpeed()
            }
        } catch (e: Exception) {
        }
    }

    private fun registerSpeed() {
        if (speedRegistered) return
        try {
            val hw = carContext.getCarService(CarHardwareManager::class.java)
            hw.carInfo.addSpeedListener(ContextCompat.getMainExecutor(carContext), speedListener)
            speedRegistered = true
        } catch (e: Exception) {
            // Auto liefert keine Geschwindigkeit -> es bleibt das GPS vom Handy
        }
    }

    private fun stopSpeed() {
        if (!speedRegistered) return
        try {
            carContext.getCarService(CarHardwareManager::class.java)
                .carInfo.removeSpeedListener(speedListener)
        } catch (e: Exception) {
        }
        speedRegistered = false
    }

    private fun releaseSurface() {
        playerView?.player = null
        try {
            presentation?.dismiss()
        } catch (e: Exception) {
        }
        virtualDisplay?.release()
        presentation = null
        virtualDisplay = null
        root = null
        playerView = null
        overlay = null
    }

    /** Bild nur im Stand. Während der Fahrt bekommt der Player keine Bildfläche, der Ton läuft weiter. */
    private fun applyState() {
        val pv = playerView ?: return
        val tv = overlay ?: return
        if (MotionState.parked) {
            pv.player = player
            tv.visibility = View.GONE
        } else {
            pv.player = null
            tv.text = if (MotionState.hasSignal) {
                "Fahrmodus\n\nDas Bild ist aus, der Ton läuft weiter.\nSobald du stehst, kommt das Bild zurück."
            } else {
                "Warte auf Tacho- oder GPS-Signal …\n\nDas Bild erscheint erst, wenn sicher ist, dass das Auto steht.\nDer Ton läuft weiter."
            }
            tv.visibility = View.VISIBLE
        }
    }

    override fun onGetTemplate(): Template {
        val playing = player.isPlaying
        val strip = ActionStrip.Builder()
            .addAction(
                Action.Builder()
                    .setTitle(if (playing) "Pause" else "Play")
                    .setOnClickListener { PlayerHolder.togglePlay(carContext) }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("-30s")
                    .setOnClickListener { player.seekBack() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("+30s")
                    .setOnClickListener { player.seekForward() }
                    .build()
            )
            .addAction(
                Action.Builder()
                    .setTitle("Videos")
                    .setOnClickListener { screenManager.push(VideoListScreen(carContext)) }
                    .build()
            )
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(strip)
            .build()
    }
}
