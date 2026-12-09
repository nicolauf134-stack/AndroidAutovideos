package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.InputType
import android.view.Display
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.security.MessageDigest
import java.util.Calendar
import java.util.Locale

/**
 * Eine Activity für Handy und Auto-Display (wie AA Browser).
 * Startmenü, Videoliste, Player, TikTok, Spiegeln, Cockpit und Auto-Daten.
 * Im Auto wird das Bild während der Fahrt abgedeckt, der Ton läuft weiter.
 */
@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private enum class Filter { ALL, FAVS, MARKED, RECENT, AZ, PLAYLIST, FOLDER }

    companion object {
        /** Fingerabdruck des festen Signaturschlüssels (Updates ohne Deinstallieren). */
        private const val FIXED_KEY_SHA256 =
            "12A7E4F75EE627614CA02794D78209D3C2C037FFAD381F29E8EEAF0390AC0AD8"
    }

    private lateinit var homePanel: View
    private lateinit var libraryPanel: View
    private lateinit var playerPanel: View
    private lateinit var webPanel: View
    private lateinit var webBar: View
    private lateinit var mirrorPanel: View
    private lateinit var cockpitPanel: View
    private lateinit var obdPanel: View
    private lateinit var panels: List<View>

    private lateinit var playerView: PlayerView
    private lateinit var backButton: Button
    private lateinit var playerTools: View
    private lateinit var playerFill: Button
    private lateinit var playerFav: Button
    private lateinit var playerMark: Button
    private lateinit var playerMarks: Button
    private lateinit var driveOverlay: View
    private lateinit var driveText: TextView
    private lateinit var drivePlayPause: Button
    private lateinit var webDesktop: Button
    private lateinit var grid: GridView
    private lateinit var emptyText: TextView
    private lateinit var libTitle: TextView
    private lateinit var libAdd: Button
    private lateinit var chips: Map<Filter, TextView>
    private lateinit var chipLists: TextView
    private lateinit var tiktok: TikTokWeb
    private lateinit var warnBanner: TextView

    private lateinit var homeGreeting: TextView
    private lateinit var homeStats: TextView
    private lateinit var continueCard: View
    private lateinit var continueThumb: ImageView
    private lateinit var continueTitle: TextView
    private lateinit var continueSub: TextView
    private lateinit var continueProgress: ProgressBar
    private lateinit var favRowTitle: View
    private lateinit var favRowScroll: View
    private lateinit var favRow: LinearLayout

    private lateinit var mirrorBox: FrameLayout
    private lateinit var mirrorSurface: SurfaceView
    private lateinit var mirrorHint: View
    private lateinit var mirrorBar: View
    private lateinit var mirrorStop: Button

    private lateinit var shiftLight: ShiftLightView
    private lateinit var gaugeRpm: GaugeView
    private lateinit var gaugeBoost: GaugeView
    private lateinit var gaugeSpeed: GaugeView
    private lateinit var coldBanner: TextView
    private lateinit var cockStatus: TextView
    private lateinit var cockConnect: Button
    private lateinit var cockCoolant: TextView
    private lateinit var cockOil: TextView
    private lateinit var cockVolt: TextView
    private lateinit var cockThrottle: TextView
    private lateinit var cockSprint: TextView

    private lateinit var obdStatus: TextView
    private lateinit var obdConnect: Button
    private lateinit var obdRpm: TextView
    private lateinit var obdSpeed: TextView
    private lateinit var obdCoolant: TextView
    private lateinit var obdBoost: TextView
    private lateinit var obdThrottle: TextView
    private lateinit var obdLoad: TextView
    private lateinit var obdIntake: TextView
    private lateinit var obdVolt: TextView
    private lateinit var obdOil: TextView

    private lateinit var player: Player
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var started = false
    private var onCarDisplay = false
    private var motionHeld = false
    private var filter = Filter.ALL
    private var listKey: String? = null
    private var shown: List<Library.Video> = emptyList()
    private val adapter = VideoAdapter()
    private var afterBt: (() -> Unit)? = null
    private lateinit var carSettings: CarMonitor.Settings
    private val beeped = HashMap<String, Long>()
    private val ui = Handler(Looper.getMainLooper())
    private val de = Locale.GERMANY

    private val accent by lazy { ContextCompat.getColor(this, R.color.av_accent) }

    private val motionListener: () -> Unit = { updateDriveState() }

    private val obdListener = object : Obd.Listener {
        override fun onData(d: Obd.Data) {
            runOnUiThread { if (!isFinishing) onCarData(d) }
        }

        override fun onStatus(s: String) {
            runOnUiThread {
                if (!isFinishing) {
                    obdStatus.text = s
                    cockStatus.text = s
                    ui.postDelayed({ afterObdStatus() }, 300)
                }
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateDriveState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateDriveState()
            updatePlayerTools()
        }
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (webPanel.visibility == View.VISIBLE && tiktok.goBack()) return
            if (playerPanel.visibility == View.VISIBLE) showLibrary() else showHome()
        }
    }

    // Einzelne Videos über die normale Dateiauswahl
    private val pickVideos =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val items = ArrayList<Pair<Uri, String>>()
            for (uri in uris) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (e: SecurityException) {
                }
                items.add(uri to displayName(uri))
            }
            val added = Library.addAll(this, items)
            if (added > 0) toast("$added Videos hinzugefügt")
            refreshAll()
        }

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            MotionState.retryGps(this)
        }

    private val btPermLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val a = afterBt
            afterBt = null
            if (granted) a?.invoke()
            else toast("Ohne Bluetooth-Berechtigung keine Auto-Daten.", true)
        }

    private val mirrorLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val data = r.data
            if (r.resultCode == RESULT_OK && data != null) {
                val i = Intent(this, MirrorService::class.java)
                    .putExtra(MirrorService.EXTRA_CODE, r.resultCode)
                    .putExtra(MirrorService.EXTRA_DATA, data)
                try {
                    ContextCompat.startForegroundService(this, i)
                } catch (e: Exception) {
                    toast("Spiegeln nicht möglich: ${e.message}", true)
                }
            } else {
                toast("Spiegeln abgebrochen")
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        player = PlayerHolder.get(this)
        carSettings = CarMonitor.settings(this)
        // "Klang für alle Apps" wieder aufnehmen, falls eingeschaltet
        if (AudioFx.globalWanted(this)) GlobalFxService.start(this)

        homePanel = findViewById(R.id.homePanel)
        libraryPanel = findViewById(R.id.libraryPanel)
        playerPanel = findViewById(R.id.playerPanel)
        webPanel = findViewById(R.id.webPanel)
        webBar = findViewById(R.id.webBar)
        mirrorPanel = findViewById(R.id.mirrorPanel)
        cockpitPanel = findViewById(R.id.cockpitPanel)
        obdPanel = findViewById(R.id.obdPanel)
        panels = listOf(homePanel, libraryPanel, playerPanel, webPanel, mirrorPanel, cockpitPanel, obdPanel)

        playerView = findViewById(R.id.playerView)
        backButton = findViewById(R.id.backButton)
        playerTools = findViewById(R.id.playerTools)
        playerFill = findViewById(R.id.playerFill)
        playerFav = findViewById(R.id.playerFav)
        playerMark = findViewById(R.id.playerMark)
        playerMarks = findViewById(R.id.playerMarks)
        driveOverlay = findViewById(R.id.driveOverlay)
        driveText = findViewById(R.id.driveText)
        drivePlayPause = findViewById(R.id.drivePlayPause)
        webDesktop = findViewById(R.id.webDesktop)
        grid = findViewById(R.id.grid)
        emptyText = findViewById(R.id.emptyText)
        libTitle = findViewById(R.id.libTitle)
        libAdd = findViewById(R.id.libAdd)
        warnBanner = findViewById(R.id.warnBanner)

        homeGreeting = findViewById(R.id.homeGreeting)
        homeStats = findViewById(R.id.homeStats)
        continueCard = findViewById(R.id.continueCard)
        continueThumb = findViewById(R.id.continueThumb)
        continueTitle = findViewById(R.id.continueTitle)
        continueSub = findViewById(R.id.continueSub)
        continueProgress = findViewById(R.id.continueProgress)
        favRowTitle = findViewById(R.id.favRowTitle)
        favRowScroll = findViewById(R.id.favRowScroll)
        favRow = findViewById(R.id.favRow)

        mirrorBox = findViewById(R.id.mirrorBox)
        mirrorSurface = findViewById(R.id.mirrorSurface)
        mirrorHint = findViewById(R.id.mirrorHint)
        mirrorBar = findViewById(R.id.mirrorBar)
        mirrorStop = findViewById(R.id.mirrorStop)

        shiftLight = findViewById(R.id.shiftLight)
        gaugeRpm = findViewById(R.id.gaugeRpm)
        gaugeBoost = findViewById(R.id.gaugeBoost)
        gaugeSpeed = findViewById(R.id.gaugeSpeed)
        coldBanner = findViewById(R.id.coldBanner)
        cockStatus = findViewById(R.id.cockStatus)
        cockConnect = findViewById(R.id.cockConnect)
        cockCoolant = findViewById(R.id.cockCoolant)
        cockOil = findViewById(R.id.cockOil)
        cockVolt = findViewById(R.id.cockVolt)
        cockThrottle = findViewById(R.id.cockThrottle)
        cockSprint = findViewById(R.id.cockSprint)

        obdStatus = findViewById(R.id.obdStatus)
        obdConnect = findViewById(R.id.obdConnect)
        obdRpm = findViewById(R.id.obdRpm)
        obdSpeed = findViewById(R.id.obdSpeed)
        obdCoolant = findViewById(R.id.obdCoolant)
        obdBoost = findViewById(R.id.obdBoost)
        obdThrottle = findViewById(R.id.obdThrottle)
        obdLoad = findViewById(R.id.obdLoad)
        obdIntake = findViewById(R.id.obdIntake)
        obdVolt = findViewById(R.id.obdVolt)
        obdOil = findViewById(R.id.obdOil)

        tiktok = TikTokWeb(
            this,
            findViewById<WebView>(R.id.webView),
            findViewById<FrameLayout>(R.id.webContainer)
        ) { fullscreen ->
            webBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        }
        updateDesktopLabel()

        // ---- Player ----
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        playerView.controllerShowTimeoutMs = 3_000
        playerView.setShowNextButton(true)
        playerView.setShowPreviousButton(true)
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                backButton.visibility = visibility
                playerTools.visibility = visibility
            }
        )
        applyPlayerFill()
        playerFill.setOnClickListener {
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)
            prefs.edit().putBoolean("player_fill", !prefs.getBoolean("player_fill", false)).apply()
            applyPlayerFill()
        }
        playerFav.setOnClickListener {
            val id = currentId() ?: return@setOnClickListener
            val now = Library.toggleFavorite(this, id)
            toast(if (now) "★ Zu Favoriten hinzugefügt" else "Aus Favoriten entfernt")
            updatePlayerTools()
        }
        playerMark.setOnClickListener { markHere("") }
        playerMark.setOnLongClickListener {
            val id = currentId()
            if (id != null) {
                val pos = player.currentPosition
                askText("Markierung benennen", "") { name ->
                    Library.addMark(this, id, pos, name)
                    toast("🔖 „$name“ bei ${format(pos)}")
                    updatePlayerTools()
                }
            }
            true
        }
        playerMarks.setOnClickListener {
            val id = currentId() ?: return@setOnClickListener
            showMarksDialog(id) { pos ->
                player.seekTo(pos)
                player.play()
            }
        }
        backButton.setOnClickListener { showLibrary() }

        // ---- Startmenü ----
        findViewById<View>(R.id.tileVideos).setOnClickListener { openList(Filter.ALL, null) }
        findViewById<View>(R.id.tileFavs).setOnClickListener { openList(Filter.FAVS, null) }
        findViewById<View>(R.id.tileLists).setOnClickListener { showListsDialog() }
        findViewById<View>(R.id.tileTiktok).setOnClickListener { showTikTok() }
        findViewById<View>(R.id.tileMirror).setOnClickListener { showMirror() }
        findViewById<View>(R.id.tileKlang).setOnClickListener { EqDialog.show(this) }
        findViewById<View>(R.id.tileCockpit).setOnClickListener { showCockpit() }
        findViewById<View>(R.id.tileObd).setOnClickListener { showObd() }
        findViewById<View>(R.id.tileAdd).setOnClickListener { showAddMenu() }

        // ---- Videoliste ----
        chips = mapOf(
            Filter.ALL to findViewById<TextView>(R.id.chipAll),
            Filter.FAVS to findViewById<TextView>(R.id.chipFavs),
            Filter.MARKED to findViewById<TextView>(R.id.chipMarked),
            Filter.RECENT to findViewById<TextView>(R.id.chipRecent),
            Filter.AZ to findViewById<TextView>(R.id.chipAz)
        )
        for ((f, chip) in chips) {
            chip.setOnClickListener {
                filter = f
                listKey = null
                refreshList()
            }
        }
        chipLists = findViewById(R.id.chipLists)
        chipLists.setOnClickListener { showListsDialog() }
        findViewById<Button>(R.id.libBack).setOnClickListener { showHome() }
        libAdd.setOnClickListener {
            when (filter) {
                Filter.PLAYLIST -> playlistMenu()
                Filter.FOLDER -> if (shown.isNotEmpty()) {
                    PlayerHolder.playList(this, shown, 0)
                    showPlayer()
                }
                else -> showAddMenu()
            }
        }

        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            PlayerHolder.playList(this, shown, position)
            showPlayer()
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { showVideoMenu(it) }
            true
        }

        // ---- TikTok ----
        findViewById<Button>(R.id.webBack).setOnClickListener { showHome() }
        findViewById<Button>(R.id.webReload).setOnClickListener { tiktok.reload() }
        webDesktop.setOnClickListener {
            tiktok.desktop = !tiktok.desktop
            updateDesktopLabel()
        }

        // ---- Spiegeln ----
        mirrorSurface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                MirrorService.attach(holder.surface)
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                MirrorService.attach(holder.surface)
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                MirrorService.attach(null)
            }
        })
        mirrorBox.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or2, ob ->
            if (r - l != or2 - ol || b - t != ob - ot) mirrorBox.post { fitMirror() }
        }
        mirrorSurface.setOnClickListener {
            mirrorBar.visibility = if (mirrorBar.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        findViewById<Button>(R.id.mirrorStart).setOnClickListener { startMirror() }
        findViewById<Button>(R.id.mirrorBack).setOnClickListener { showHome() }
        mirrorStop.setOnClickListener { MirrorService.stop(this) }

        // ---- Cockpit ----
        gaugeRpm.apply { minV = 0f; maxV = 7000f; label = "Drehzahl"; unit = "U/min" }
        gaugeBoost.apply { minV = -1f; maxV = 1.6f; decimals = 2; warnFrom = 1.4f; label = "Ladedruck"; unit = "bar" }
        gaugeSpeed.apply { minV = 0f; maxV = 260f; label = "Tempo"; unit = "km/h" }
        findViewById<Button>(R.id.cockBack).setOnClickListener { showHome() }
        cockConnect.setOnClickListener { toggleObd() }
        findViewById<Button>(R.id.cockTrips).setOnClickListener { showTrips() }
        findViewById<Button>(R.id.cockSettings).setOnClickListener { showCockpitSettings() }
        shiftLight.setOnClickListener { showCockpitSettings() }
        cockSprint.setOnClickListener {
            if (!Obd.isConnected) {
                toast("Erst den OBD-Adapter verbinden.")
            } else {
                CarMonitor.armSprint()
                cockSprint.text = CarMonitor.sprintText(this)
            }
        }
        updateCockpit(Obd.Data())

        // ---- Auto-Daten, Fahrmodus ----
        findViewById<Button>(R.id.obdBack).setOnClickListener { showHome() }
        obdConnect.setOnClickListener { toggleObd() }
        findViewById<Button>(R.id.obdDtc).setOnClickListener { readDtc() }
        findViewById<Button>(R.id.driveBack).setOnClickListener { showLibrary() }
        drivePlayPause.setOnClickListener { PlayerHolder.togglePlay(this) }

        onBackPressedDispatcher.addCallback(this, backCallback)

        onCarDisplay = isOnCarDisplay()
        if (!onCarDisplay) requestNeededPermissions()

        // Läuft schon ein Video (z. B. vom Handy gestartet), direkt den Player zeigen
        if (player.mediaItemCount > 0 && player.isPlaying) showPlayer() else showHome()
    }

    override fun onStart() {
        super.onStart()
        started = true
        onCarDisplay = isOnCarDisplay()
        playerView.player = player
        player.addListener(playerListener)
        // Verbindet sich mit dem Wiedergabe-Dienst, damit der Ton im Hintergrund weiterläuft
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        MirrorService.listener = {
            updateMirrorUi()
            updateDriveState()
        }
        syncMotion()
        refreshAll()
        updatePlayerTools()
        updateMirrorUi()
        updateConnectButtons()
        updateDriveState()
    }

    override fun onResume() {
        super.onResume()
        if (webPanel.visibility == View.VISIBLE) tiktok.resume()
    }

    override fun onStop() {
        started = false
        syncMotion()
        Obd.disconnect()
        CarMonitor.endTrip(this)
        showWarnings(emptyList())
        MirrorService.listener = null
        player.removeListener(playerListener)
        playerView.player = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        PlayerHolder.savePosition()
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        onCarDisplay = isOnCarDisplay()
        syncMotion()
        updateDriveState()
    }

    /** Läuft die App gerade auf dem Auto-Display (nicht auf dem Handy-Bildschirm)? */
    @Suppress("DEPRECATION")
    private fun isOnCarDisplay(): Boolean {
        return try {
            val d: Display? =
                if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
            d != null && d.displayId != Display.DEFAULT_DISPLAY
        } catch (e: Exception) {
            false
        }
    }

    private fun syncMotion() {
        val want = started && onCarDisplay
        if (want && !motionHeld) {
            MotionState.acquire(this)
            MotionState.addListener(motionListener)
            motionHeld = true
        } else if (!want && motionHeld) {
            MotionState.removeListener(motionListener)
            MotionState.release()
            motionHeld = false
        }
    }

    private fun toast(msg: String, long: Boolean = false) {
        Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    private fun askText(title: String, initial: String, onOk: (String) -> Unit) {
        val input = EditText(this)
        input.setText(initial)
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("OK") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) onOk(t)
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Ansichten ----------

    private fun showOnly(target: View) {
        if (webPanel.visibility == View.VISIBLE && target !== webPanel) tiktok.pause()
        for (p in panels) p.visibility = if (p === target) View.VISIBLE else View.GONE
        backCallback.isEnabled = target !== homePanel
        if (target === playerPanel || target === webPanel || target === mirrorPanel || target === cockpitPanel) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateDriveState()
    }

    private fun showHome() {
        showOnly(homePanel)
        refreshHome()
    }

    private fun showLibrary() {
        showOnly(libraryPanel)
        refreshList()
    }

    private fun openList(f: Filter, key: String?) {
        filter = f
        listKey = key
        showLibrary()
    }

    private fun showPlayer() {
        showOnly(playerPanel)
        updatePlayerTools()
    }

    private fun showTikTok() {
        if (player.isPlaying) player.pause()
        showOnly(webPanel)
        tiktok.resume()
        tiktok.openIfEmpty()
    }

    private fun showMirror() {
        if (player.isPlaying) player.pause()
        mirrorBar.visibility = View.VISIBLE
        showOnly(mirrorPanel)
        updateMirrorUi()
    }

    private fun showCockpit() {
        showOnly(cockpitPanel)
        updateConnectButtons()
        // Mit dem zuletzt benutzten Adapter automatisch verbinden
        if (!Obd.isConnected) {
            ensureBtPermission {
                val dev = Obd.lastDevice(this)
                if (dev != null && !Obd.adapterOff()) {
                    Obd.connect(this, dev, obdListener)
                    updateConnectButtons()
                }
            }
        }
    }

    private fun showObd() {
        showOnly(obdPanel)
        updateConnectButtons()
    }

    private fun refreshAll() {
        refreshHome()
        refreshList()
    }

    // ---------- Startmenü ----------

    @Suppress("DEPRECATION")
    private fun signerSha(): String? {
        return try {
            val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners
            } else {
                packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val s = sigs?.firstOrNull() ?: return null
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
                .joinToString("") { "%02X".format(it) }
        } catch (e: Exception) {
            null
        }
    }

    private fun versionLine(): String {
        val v = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
        } catch (e: Exception) {
            "?"
        }
        val fixed = signerSha() == FIXED_KEY_SHA256
        return "v$v  ·  " + if (fixed) "✓ Updates ohne Deinstallieren" else "⚠ Testschlüssel"
    }

    private fun refreshHome() {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        homeGreeting.text = when (hour) {
            in 5..10 -> "Guten Morgen"
            in 11..17 -> "Guten Tag"
            in 18..22 -> "Guten Abend"
            else -> "Gute Nacht"
        }
        val all = Library.videos(this)
        val favs = Library.favorites(this)
        homeStats.text = "${all.size} Videos  ·  ${favs.size} Favoriten  ·  " + versionLine()

        // Weiterschauen
        val lastId = Library.last(this)
        val last = all.firstOrNull { it.uri == lastId }
        if (last == null) {
            continueCard.visibility = View.GONE
        } else {
            continueCard.visibility = View.VISIBLE
            continueTitle.text = last.title
            val pos = Library.position(this, last.uri)
            val dur = Library.duration(this, last.uri)
            continueSub.text = when {
                pos > 0 && dur > 0 -> "Weiter bei " + format(pos) + " von " + format(dur)
                pos > 0 -> "Weiter bei " + format(pos)
                else -> "Von vorne abspielen"
            }
            continueProgress.progress =
                if (dur > 0) (pos * 1000 / dur).toInt().coerceIn(0, 1000) else 0
            setThumb(continueThumb, last.uri) { if (homePanel.visibility == View.VISIBLE) refreshHome() }
            continueCard.setOnClickListener {
                val idx = all.indexOfFirst { it.uri == last.uri }
                if (idx >= 0) {
                    PlayerHolder.playList(this, all, idx)
                    showPlayer()
                }
            }
        }

        // Favoriten-Reihe
        favRow.removeAllViews()
        val hasFavs = favs.isNotEmpty()
        favRowTitle.visibility = if (hasFavs) View.VISIBLE else View.GONE
        favRowScroll.visibility = if (hasFavs) View.VISIBLE else View.GONE
        favs.take(30).forEachIndexed { i, v ->
            val item = layoutInflater.inflate(R.layout.item_fav, favRow, false)
            item.findViewById<TextView>(R.id.favTitle).text = v.title
            setThumb(item.findViewById(R.id.favThumb), v.uri) {
                if (homePanel.visibility == View.VISIBLE) refreshHome()
            }
            item.setOnClickListener {
                PlayerHolder.playList(this, favs, i)
                showPlayer()
            }
            favRow.addView(item)
        }
    }

    private fun setThumb(img: ImageView, uri: String, onReady: () -> Unit) {
        img.clipToOutline = true
        val bmp = Thumbs.get(this, uri, onReady)
        if (bmp != null) img.setImageBitmap(bmp) else img.setImageDrawable(null)
    }

    private fun showAddMenu() {
        AlertDialog.Builder(this)
            .setTitle("Videos hinzufügen")
            .setItems(
                arrayOf(
                    "🎞  Einzelne Videos auswählen",
                    "📁  Ordner wählen (auch versteckte)",
                    "🔍  Ganzes Handy durchsuchen"
                )
            ) { _, which ->
                when (which) {
                    0 -> pickVideos.launch(arrayOf("video/*"))
                    1 -> if (ensureStorageAccess()) browse(Storage.root())
                    2 -> if (ensureStorageAccess()) importFolder(Storage.root())
                }
            }
            .show()
    }

    // ---------- Playlists und Ordner ----------

    private fun showListsDialog() {
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            labels.add(label)
            actions.add(action)
        }
        add("➕  Neue Playlist") {
            askText("Neue Playlist", "") { n ->
                Library.createPlaylist(this, n)
                openList(Filter.PLAYLIST, n)
            }
        }
        for (n in Library.playlistNames(this)) {
            add("📂  $n  (${Library.playlist(this, n).size})") { openList(Filter.PLAYLIST, n) }
        }
        for (f in Library.folders(this)) {
            add("📁  ${f.name}  (${f.videos.size})") { openList(Filter.FOLDER, f.path) }
        }
        AlertDialog.Builder(this)
            .setTitle("Playlists & Ordner")
            .setItems(labels.toTypedArray()) { _, w -> actions[w]() }
            .setNegativeButton("Schließen", null)
            .show()
    }

    private fun playlistMenu() {
        val name = listKey ?: return
        AlertDialog.Builder(this)
            .setTitle("📂 $name")
            .setItems(
                arrayOf(
                    "▶  Ganze Playlist abspielen",
                    "➕  Videos hinzufügen",
                    "🔢  Sortieren (Folge 1, 2, 10 …)",
                    "✏  Umbenennen",
                    "🗑  Playlist löschen"
                )
            ) { _, w -> playlistAction(name, w) }
            .show()
    }

    private fun playlistAction(name: String, w: Int) {
        when (w) {
            0 -> if (shown.isNotEmpty()) {
                PlayerHolder.playList(this, shown, 0)
                showPlayer()
            }
            1 -> pickVideosForPlaylist(name)
            2 -> {
                Library.sortPlaylist(this, name)
                refreshList()
            }
            3 -> askText("Playlist umbenennen", name) { n ->
                Library.renamePlaylist(this, name, n)
                listKey = n
                refreshList()
            }
            4 -> AlertDialog.Builder(this)
                .setTitle("„$name“ löschen?")
                .setMessage("Nur die Playlist wird gelöscht, die Videos bleiben.")
                .setPositiveButton("Löschen") { _, _ ->
                    Library.deletePlaylist(this, name)
                    filter = Filter.ALL
                    listKey = null
                    refreshList()
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
    }

    private fun pickVideosForPlaylist(name: String) {
        val inList = Library.playlistUris(this, name).toSet()
        val cand = Library.videos(this).filter { it.uri !in inList }
            .sortedWith(compareBy<Library.Video, String>(Library.NATURAL) { it.title })
        if (cand.isEmpty()) {
            toast("Alle Videos sind schon in der Playlist.")
            return
        }
        val checked = BooleanArray(cand.size)
        AlertDialog.Builder(this)
            .setTitle("Videos für „$name“")
            .setMultiChoiceItems(cand.map { it.title }.toTypedArray(), checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Hinzufügen") { _, _ ->
                val sel = cand.filterIndexed { i, _ -> checked[i] }.map { it.uri }
                val n = Library.addToPlaylist(this, name, sel)
                toast("$n Videos hinzugefügt")
                refreshList()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun addToPlaylistDialog(uris: List<String>) {
        val names = Library.playlistNames(this)
        val labels = (listOf("➕  Neue Playlist …") + names.map { "📂  $it" }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Zu Playlist hinzufügen")
            .setItems(labels) { _, w ->
                if (w == 0) {
                    askText("Neue Playlist", "") { n ->
                        Library.createPlaylist(this, n)
                        Library.addToPlaylist(this, n, uris)
                        toast("Zu „$n“ hinzugefügt")
                    }
                } else {
                    val n = names[w - 1]
                    val c = Library.addToPlaylist(this, n, uris)
                    toast(if (c > 0) "Zu „$n“ hinzugefügt" else "Ist schon in „$n“")
                    refreshList()
                }
            }
            .show()
    }

    // ---------- Videoliste ----------

    private fun refreshList() {
        val all = Library.videos(this)
        var folderName = ""
        shown = when (filter) {
            Filter.ALL -> all
            Filter.FAVS -> Library.favorites(this)
            Filter.MARKED -> Library.markedVideos(this)
            Filter.RECENT -> Library.recent(this)
            Filter.AZ -> all.sortedWith(compareBy<Library.Video, String>(Library.NATURAL) { it.title })
            Filter.PLAYLIST -> Library.playlist(this, listKey ?: "")
            Filter.FOLDER -> {
                val f = Library.folders(this).firstOrNull { it.path == listKey }
                folderName = f?.name ?: ""
                f?.videos ?: emptyList()
            }
        }
        libTitle.text = when (filter) {
            Filter.ALL -> "Alle Videos"
            Filter.FAVS -> "Favoriten"
            Filter.MARKED -> "Markierte Videos"
            Filter.RECENT -> "Zuletzt gesehen"
            Filter.AZ -> "Videos A–Z"
            Filter.PLAYLIST -> "📂 " + (listKey ?: "")
            Filter.FOLDER -> "📁 $folderName"
        }
        libAdd.text = when (filter) {
            Filter.PLAYLIST -> "⋮ Playlist"
            Filter.FOLDER -> "▶ Alle abspielen"
            else -> "+ Hinzufügen"
        }
        val dark = ContextCompat.getColor(this, R.color.av_bg)
        for ((f, chip) in chips) {
            val on = f == filter
            chip.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
            chip.setTextColor(if (on) dark else Color.WHITE)
        }
        val listsOn = filter == Filter.PLAYLIST || filter == Filter.FOLDER
        chipLists.setBackgroundResource(if (listsOn) R.drawable.bg_chip_on else R.drawable.bg_chip)
        chipLists.setTextColor(if (listsOn) dark else Color.WHITE)

        emptyText.text = when {
            all.isEmpty() -> "Noch keine Videos.\nTippe oben auf „+ Hinzufügen“."
            filter == Filter.FAVS -> "Noch keine Favoriten.\nTippe bei einem Video auf den Stern ☆."
            filter == Filter.MARKED -> "Noch keine Markierungen.\nIm laufenden Video auf „🔖 Markieren“ tippen."
            filter == Filter.RECENT -> "Noch nichts angesehen."
            filter == Filter.PLAYLIST -> "Diese Playlist ist leer.\nOben auf „⋮ Playlist“ → „Videos hinzufügen“ tippen\noder bei einem Video lange drücken."
            else -> ""
        }
        emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun showVideoMenu(v: Library.Video) {
        val fav = Library.isFavorite(this, v.uri)
        val marks = Library.marks(this, v.uri)
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        fun add(label: String, action: () -> Unit) {
            labels.add(label)
            actions.add(action)
        }
        add(if (fav) "☆  Aus Favoriten entfernen" else "★  Zu Favoriten") {
            Library.toggleFavorite(this, v.uri)
            refreshAll()
        }
        add("📂  Zu Playlist hinzufügen") { addToPlaylistDialog(listOf(v.uri)) }
        val key = listKey
        if (filter == Filter.PLAYLIST && key != null) {
            add("➖  Aus dieser Playlist entfernen") {
                Library.removeFromPlaylist(this, key, v.uri)
                refreshList()
            }
        }
        if (marks.isNotEmpty()) {
            add("📑  Markierungen (${marks.size})") {
                showMarksDialog(v.uri) { pos -> playAt(v, pos) }
            }
        }
        add("✏  Umbenennen") { renameVideo(v) }
        add("🗑  Aus der Liste entfernen") { confirmRemove(v) }
        AlertDialog.Builder(this)
            .setTitle(v.title)
            .setItems(labels.toTypedArray()) { _, w -> actions[w]() }
            .show()
    }

    private fun playAt(v: Library.Video, pos: Long) {
        val idx = shown.indexOfFirst { it.uri == v.uri }
        if (idx < 0) return
        PlayerHolder.playList(this, shown, idx)
        player.seekTo(pos)
        showPlayer()
    }

    private fun renameVideo(v: Library.Video) {
        askText("Umbenennen", v.title) { t ->
            Library.rename(this, v.uri, t)
            refreshAll()
        }
    }

    private fun confirmRemove(video: Library.Video) {
        AlertDialog.Builder(this)
            .setTitle("Video entfernen?")
            .setMessage(video.title + "\n\nDie Datei selbst bleibt auf dem Handy.")
            .setPositiveButton("Entfernen") { _, _ ->
                Library.remove(this, video.uri)
                refreshAll()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Markierungen im Player ----------

    private fun currentId(): String? = player.currentMediaItem?.mediaId

    private fun markHere(label: String) {
        val id = currentId()
        if (id == null) {
            toast("Gerade läuft kein Video.")
            return
        }
        val pos = player.currentPosition
        Library.addMark(this, id, pos, label)
        toast("🔖 Markiert bei ${format(pos)}")
        updatePlayerTools()
    }

    private fun updatePlayerTools() {
        if (!::playerFav.isInitialized) return
        val id = currentId()
        if (id == null) {
            playerFav.text = "☆"
            playerMarks.text = "📑 0"
            playerView.setExtraAdGroupMarkers(null, null)
            return
        }
        val fav = Library.isFavorite(this, id)
        playerFav.text = if (fav) "★" else "☆"
        playerFav.setTextColor(if (fav) accent else Color.WHITE)
        val marks = Library.marks(this, id)
        playerMarks.text = "📑 ${marks.size}"
        // Markierungen als Punkte auf der Zeitleiste
        playerView.setExtraAdGroupMarkers(marks.map { it.pos }.toLongArray(), BooleanArray(marks.size))
    }

    private fun showMarksDialog(uri: String, onPick: (Long) -> Unit) {
        val marks = Library.marks(this, uri)
        if (marks.isEmpty()) {
            toast("Noch keine Markierungen. Im Video auf „🔖 Markieren“ tippen.", true)
            return
        }
        val labels = marks.map { format(it.pos) + "   " + it.label.ifEmpty { "Markierung" } }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("📑 Markierungen – zum Springen antippen")
            .setItems(labels) { _, w -> onPick(marks[w].pos) }
            .setNeutralButton("Löschen …") { _, _ -> deleteMarksDialog(uri) }
            .setNegativeButton("Schließen", null)
            .show()
    }

    private fun deleteMarksDialog(uri: String) {
        val marks = Library.marks(this, uri)
        val labels = marks.map { format(it.pos) + "   " + it.label.ifEmpty { "Markierung" } }.toTypedArray()
        val checked = BooleanArray(marks.size)
        AlertDialog.Builder(this)
            .setTitle("Markierungen löschen")
            .setMultiChoiceItems(labels, checked) { _, w, c -> checked[w] = c }
            .setPositiveButton("Löschen") { _, _ ->
                Library.removeMarks(this, uri, marks.filterIndexed { i, _ -> checked[i] }.map { it.pos })
                updatePlayerTools()
                refreshList()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Bildschirm spiegeln ----------

    private fun startMirror() {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            mirrorLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            toast("Spiegeln wird nicht unterstützt: ${e.message}", true)
        }
    }

    private fun updateMirrorUi() {
        if (!::mirrorHint.isInitialized) return
        val on = MirrorService.running
        mirrorHint.visibility = if (on) View.GONE else View.VISIBLE
        mirrorStop.visibility = if (on) View.VISIBLE else View.GONE
        if (on && MirrorService.width > 0) {
            mirrorSurface.holder.setFixedSize(MirrorService.width, MirrorService.height)
            fitMirror()
        }
    }

    /** Bild mit richtigem Seitenverhältnis so groß wie möglich anzeigen. */
    private fun fitMirror() {
        val bw = mirrorBox.width
        val bh = mirrorBox.height
        val vw = MirrorService.width
        val vh = MirrorService.height
        if (bw == 0 || bh == 0 || vw == 0 || vh == 0) return
        val scale = minOf(bw.toFloat() / vw, bh.toFloat() / vh)
        val w = (vw * scale).toInt()
        val h = (vh * scale).toInt()
        val lp = mirrorSurface.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h) {
            mirrorSurface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        }
    }

    // ---------- Cockpit, Warnungen, Fahrten ----------

    private fun onCarData(d: Obd.Data) {
        updateObd(d)
        updateCockpit(d)
        showWarnings(CarMonitor.onData(this, d, carSettings))
    }

    private fun afterObdStatus() {
        if (isFinishing) return
        if (!Obd.isConnected) {
            CarMonitor.endTrip(this)
            showWarnings(emptyList())
        }
        updateConnectButtons()
    }

    private fun updateConnectButtons() {
        val t = if (Obd.isConnected) "Trennen" else "Verbinden"
        obdConnect.text = t
        cockConnect.text = t
    }

    private fun toggleObd() {
        if (Obd.isConnected) {
            Obd.disconnect()
            CarMonitor.endTrip(this)
            showWarnings(emptyList())
            obdStatus.text = "Getrennt"
            cockStatus.text = "Getrennt"
            updateConnectButtons()
        } else {
            connectObd()
        }
    }

    private fun updateCockpit(d: Obd.Data) {
        val s = carSettings
        val cold = CarMonitor.isCold(d, s)
        val limit = if (cold == true) s.coldMaxRpm else s.shiftRpm
        shiftLight.shiftRpm = limit
        shiftLight.startRpm = (limit - if (cold == true) 1500 else 2500).coerceAtLeast(800)
        shiftLight.rpm = d.rpm
        gaugeRpm.warnFrom = limit.toFloat()
        gaugeRpm.value = d.rpm?.toFloat()
        gaugeSpeed.value = d.speed?.toFloat()
        gaugeBoost.value = d.mapKpa?.let { (it - 101) / 100f }
        when (cold) {
            true -> {
                coldBanner.text = "❄ KALTMODUS  ·  max. $limit U/min  ·  Wasser ${d.coolant ?: "—"} °C  ·  Öl ${d.oilTemp ?: "—"} °C"
                coldBanner.setBackgroundResource(R.drawable.bg_cold)
            }
            false -> {
                coldBanner.text = "✓ Motor warm  ·  Schaltpunkt $limit U/min"
                coldBanner.setBackgroundResource(R.drawable.bg_warm)
            }
            null -> {
                coldBanner.text = if (Obd.isConnected) "Warte auf Motortemperatur …" else "OBD-Adapter verbinden, um das Cockpit zu starten"
                coldBanner.setBackgroundResource(R.drawable.bg_card_static)
            }
        }
        cockCoolant.text = "Kühlwasser\n" + (d.coolant?.let { "$it °C" } ?: "—")
        cockOil.text = "Öl\n" + (d.oilTemp?.let { "$it °C" } ?: "—")
        cockVolt.text = "Spannung\n" + (d.volt?.let { String.format(de, "%.1f V", it) } ?: "—")
        cockThrottle.text = "Gas\n" + (d.throttle?.let { "$it %" } ?: "—")
        cockSprint.text = CarMonitor.sprintText(this)
    }

    private fun showWarnings(list: List<Pair<String, String>>) {
        if (list.isEmpty()) {
            warnBanner.visibility = View.GONE
            return
        }
        warnBanner.text = list.joinToString("\n") { it.second }
        warnBanner.visibility = View.VISIBLE
        val now = SystemClock.elapsedRealtime()
        for ((k, _) in list) {
            val last = beeped[k] ?: 0L
            if (now - last > 15_000) {
                beeped[k] = now
                beep()
            }
        }
    }

    private fun beep() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
            tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 500)
            ui.postDelayed({ tg.release() }, 900)
        } catch (e: Exception) {
        }
    }

    private fun showTrips() {
        val lines = CarMonitor.tripLines(this)
        AlertDialog.Builder(this)
            .setTitle("📒 Fahrten")
            .setMessage(
                if (lines.isEmpty()) "Noch keine Fahrten gespeichert.\nEine Fahrt wird aufgezeichnet, solange der OBD-Adapter verbunden ist und der Motor läuft."
                else lines.joinToString("\n\n")
            )
            .setPositiveButton("OK", null)
            .setNeutralButton("Alle löschen") { _, _ -> CarMonitor.clearTrips(this) }
            .show()
    }

    private fun showCockpitSettings() {
        val s = carSettings
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        val pad = (20 * resources.displayMetrics.density).toInt()
        box.setPadding(pad, pad / 2, pad, 0)
        fun field(label: String, v: Int): EditText {
            val tv = TextView(this)
            tv.text = label
            box.addView(tv)
            val e = EditText(this)
            e.inputType = InputType.TYPE_CLASS_NUMBER
            e.setText(v.toString())
            box.addView(e)
            return e
        }
        val eShift = field("Schaltpunkt bei warmem Motor (U/min)", s.shiftRpm)
        val eCold = field("Höchstdrehzahl bei kaltem Motor (U/min)", s.coldMaxRpm)
        val eCool = field("Warm ab Kühlwasser (°C)", s.warmCoolant)
        val eOil = field("Warm ab Öl (°C), falls das Auto Öl meldet", s.warmOil)
        val scroll = ScrollView(this)
        scroll.addView(box)
        AlertDialog.Builder(this)
            .setTitle("Schaltblitz & Kaltmodus")
            .setView(scroll)
            .setPositiveButton("Speichern") { _, _ ->
                fun num(e: EditText, def: Int, lo: Int, hi: Int) =
                    (e.text.toString().toIntOrNull() ?: def).coerceIn(lo, hi)
                val n = CarMonitor.Settings(
                    num(eShift, s.shiftRpm, 2000, 8000),
                    num(eCold, s.coldMaxRpm, 1500, 6000),
                    num(eCool, s.warmCoolant, 40, 110),
                    num(eOil, s.warmOil, 40, 130)
                )
                CarMonitor.saveSettings(this, n)
                carSettings = n
                toast("Gespeichert")
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // ---------- Auto-Daten (OBD2) ----------

    private fun ensureBtPermission(action: () -> Unit) {
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            afterBt = action
            btPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            action()
        }
    }

    @SuppressLint("MissingPermission")
    private fun deviceName(d: BluetoothDevice): String =
        try { d.name ?: d.address } catch (e: Exception) { d.address }

    private fun connectObd() {
        ensureBtPermission {
            if (Obd.adapterOff()) {
                toast("Bitte Bluetooth am Handy einschalten.", true)
                return@ensureBtPermission
            }
            val devices = Obd.pairedDevices(this)
            if (devices.isEmpty()) {
                AlertDialog.Builder(this)
                    .setTitle("Kein Adapter gefunden")
                    .setMessage("Koppel zuerst deinen OBD2-Bluetooth-Adapter in den Bluetooth-Einstellungen des Handys (meist PIN 1234 oder 0000). Dann hier erneut auf „Verbinden“.")
                    .setPositiveButton("OK", null)
                    .show()
                return@ensureBtPermission
            }
            val names = devices.map { deviceName(it) }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("OBD2-Adapter wählen")
                .setItems(names) { _, which ->
                    Obd.connect(this, devices[which], obdListener)
                    updateConnectButtons()
                }
                .show()
        }
    }

    private fun readDtc() {
        if (!Obd.isConnected) {
            toast("Erst verbinden.")
            return
        }
        toast("Lese Fehlercodes …")
        Obd.readDtcs { list ->
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val msg = if (list.isEmpty()) "Keine gespeicherten Fehlercodes."
                else list.joinToString("\n") + "\n\n(Codes selbst nachschlagen. Löschen geht nur mit richtigem Diagnosegerät wie VCDS.)"
                AlertDialog.Builder(this)
                    .setTitle("Fehlercodes")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun updateObd(d: Obd.Data) {
        fun s(v: Int?, unit: String) = if (v == null) "—" else "$v $unit"
        obdRpm.text = "Drehzahl\n" + s(d.rpm, "U/min")
        obdSpeed.text = "Tempo\n" + s(d.speed, "km/h")
        obdCoolant.text = "Kühlwasser\n" + s(d.coolant, "°C")
        val boost = d.mapKpa?.let { it - 101 }
        obdBoost.text = "Ladedruck\n" + (
            if (d.mapKpa == null) "—"
            else "${d.mapKpa} kPa" + (if (boost != null && boost > 0) "  (+$boost)" else "")
            )
        obdThrottle.text = "Gaspedal\n" + s(d.throttle, "%")
        obdLoad.text = "Motorlast\n" + s(d.load, "%")
        obdIntake.text = "Ansaugluft\n" + s(d.intakeTemp, "°C")
        obdVolt.text = "Spannung\n" + (d.voltage ?: "—")
        obdOil.text = "Öltemperatur\n" + s(d.oilTemp, "°C")
    }

    // ---------- Speicherzugriff (auch versteckte / .nomedia-Videos) ----------

    /** Prüft „Zugriff auf alle Dateien“ und fragt ihn sonst an. */
    private fun ensureStorageAccess(): Boolean {
        if (Storage.hasAccess(this)) return true
        if (Build.VERSION.SDK_INT >= 30) {
            toast("Bitte „Zugriff auf alle Dateien“ für AutoVideo erlauben, dann zurück und nochmal tippen.", true)
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (e: Exception) {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                } catch (e2: Exception) {
                }
            }
        } else {
            askPermissions.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE))
        }
        return false
    }

    /** Eigene Ordnerauswahl, die auch versteckte Ordner zeigt. */
    private fun browse(dir: File) {
        val root = Storage.root()
        val subs = Storage.subfolders(dir)
        val labels = ArrayList<String>()
        val atRoot = dir.absolutePath == root.absolutePath
        if (!atRoot) labels.add("⬆  Eine Ebene höher")
        for (s in subs) labels.add("📁  " + s.name)
        val path = dir.absolutePath.removePrefix(root.absolutePath).ifEmpty { "/" }
        val count = Storage.videoCount(dir)
        AlertDialog.Builder(this)
            .setTitle("$path  ($count Videos direkt hier)")
            .setItems(labels.toTypedArray()) { _, which ->
                if (!atRoot && which == 0) {
                    browse(dir.parentFile ?: root)
                } else {
                    browse(subs[if (atRoot) which else which - 1])
                }
            }
            .setPositiveButton("Diesen Ordner übernehmen") { _, _ -> importFolder(dir) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    /** Sucht alle Videos im Ordner samt Unterordnern (auch versteckte) und fügt sie hinzu. */
    private fun importFolder(dir: File) {
        toast("Suche Videos …")
        val app = applicationContext
        Thread {
            val result = Storage.ScanResult()
            Storage.scan(dir, result)
            val found = result.videos
            val items = found.map { Uri.fromFile(it) to Storage.title(it) }
            runOnUiThread {
                val added = Library.addAll(app, items)
                refreshAll()
                val msg = StringBuilder(
                    if (found.isEmpty()) "Keine abspielbaren Videos gefunden."
                    else "${found.size} Videos gefunden, $added neu hinzugefügt."
                )
                if (result.unreadable > 0) {
                    msg.append(
                        "\n\n${result.unreadable} Dateien ohne Endung lassen sich nicht als Video lesen. " +
                            "Sie sind wahrscheinlich verschlüsselt, z. B. vom Privat-Safe des Handys. " +
                            "Solche Dateien kann keine fremde App abspielen. " +
                            "Verschiebe sie zuerst im Privat-Safe nach draußen („Herausverschieben“), " +
                            "am besten in einen versteckten Ordner – den findet AutoVideo."
                    )
                }
                if (!isFinishing) {
                    AlertDialog.Builder(this)
                        .setTitle("Suche fertig")
                        .setMessage(msg)
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }.start()
    }

    // ---------- Player ----------

    /** Bildgröße im Player: Normal (ganzes Bild) oder Füllen (bis zum Rand, Ränder abgeschnitten). */
    private fun applyPlayerFill() {
        val fill = getSharedPreferences("settings", MODE_PRIVATE).getBoolean("player_fill", false)
        playerView.resizeMode =
            if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        playerFill.text = if (fill) "Bild: Füllen" else "Bild: Normal"
    }

    private fun updateDesktopLabel() {
        webDesktop.text = if (tiktok.desktop) "Ansicht: Desktop" else "Ansicht: Handy"
    }

    /** Im Auto während der Fahrt: Bild abdecken, Ton läuft weiter. */
    private fun updateDriveState() {
        if (!::player.isInitialized || !::mirrorPanel.isInitialized) return
        val inPlayer = playerPanel.visibility == View.VISIBLE
        val inWeb = webPanel.visibility == View.VISIBLE
        val inMirror = mirrorPanel.visibility == View.VISIBLE && MirrorService.running
        val block = onCarDisplay && !MotionState.parked
        if (block && (inPlayer || inWeb || inMirror)) {
            if (inPlayer) playerView.hideController()
            val title = when {
                inWeb -> "TikTok"
                inMirror -> "Handy-Bildschirm"
                else -> player.currentMediaItem?.mediaMetadata?.title?.toString()
            }
            val head = if (title != null) "$title\n\n" else ""
            driveText.text = head + if (MotionState.hasSignal) {
                "Fahrmodus: Das Bild ist aus, der Ton läuft weiter.\nSobald das Auto steht, kommt das Bild zurück."
            } else {
                "Warte auf GPS-Signal …\nDas Bild erscheint, sobald sicher ist, dass das Auto steht.\n(Standort-Berechtigung für AutoVideo am Handy erlauben.)"
            }
            drivePlayPause.visibility = if (inPlayer) View.VISIBLE else View.GONE
            driveOverlay.visibility = View.VISIBLE
        } else {
            driveOverlay.visibility = View.GONE
        }
        drivePlayPause.text = if (player.isPlaying) "Pause" else "Abspielen"
    }

    private fun displayName(uri: Uri): String {
        val name = try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (e: Exception) {
            null
        } ?: uri.lastPathSegment ?: "Video"
        return if (name.contains('.')) name.substringBeforeLast('.') else name
    }

    private fun requestNeededPermissions() {
        val wanted = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        if (Build.VERSION.SDK_INT < 30) wanted.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) askPermissions.launch(missing.toTypedArray())
    }

    private fun format(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    private inner class VideoAdapter : BaseAdapter() {
        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_video, parent, false)
            val ctx = this@MainActivity
            val video = shown[position]
            v.findViewById<TextView>(R.id.title).text = video.title

            val pos = Library.position(ctx, video.uri)
            val dur = Library.duration(ctx, video.uri)
            val markCount = Library.marks(ctx, video.uri).size
            val base = when {
                pos > 0 -> "Weiter bei " + format(pos)
                Library.lastPlayed(ctx, video.uri) > 0 -> "Angesehen"
                else -> "Neu"
            }
            v.findViewById<TextView>(R.id.subtitle).text =
                if (markCount > 0) "$base  ·  🔖 $markCount" else base

            val bar = v.findViewById<ProgressBar>(R.id.progress)
            if (dur > 0 && pos > 0) {
                bar.visibility = View.VISIBLE
                bar.progress = (pos * 1000 / dur).toInt().coerceIn(0, 1000)
            } else {
                bar.visibility = View.INVISIBLE
            }

            val durView = v.findViewById<TextView>(R.id.duration)
            if (dur > 0) {
                durView.visibility = View.VISIBLE
                durView.text = format(dur)
            } else {
                durView.visibility = View.GONE
            }

            val star = v.findViewById<TextView>(R.id.fav)
            val isFav = Library.isFavorite(ctx, video.uri)
            star.text = if (isFav) "★" else "☆"
            star.setTextColor(if (isFav) accent else Color.WHITE)
            star.setOnClickListener {
                val now = Library.toggleFavorite(ctx, video.uri)
                toast(if (now) "Zu Favoriten hinzugefügt" else "Aus Favoriten entfernt")
                if (filter == Filter.FAVS) refreshList() else notifyDataSetChanged()
            }

            setThumb(v.findViewById(R.id.thumb), video.uri) { notifyDataSetChanged() }
            return v
        }
    }
}
