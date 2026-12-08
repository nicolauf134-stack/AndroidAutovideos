package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Display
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
import java.util.Calendar

/**
 * Eine Activity für Handy und Auto-Display (wie AA Browser).
 * Startmenü, Videoliste, Player, TikTok und Auto-Daten.
 * Im Auto wird das Bild während der Fahrt abgedeckt, der Ton läuft weiter.
 */
@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private enum class Filter { ALL, FAVS, RECENT, AZ }

    private lateinit var homePanel: View
    private lateinit var libraryPanel: View
    private lateinit var playerPanel: View
    private lateinit var webPanel: View
    private lateinit var webBar: View
    private lateinit var obdPanel: View
    private lateinit var panels: List<View>

    private lateinit var playerView: PlayerView
    private lateinit var backButton: Button
    private lateinit var playerFill: Button
    private lateinit var driveOverlay: View
    private lateinit var driveText: TextView
    private lateinit var drivePlayPause: Button
    private lateinit var webDesktop: Button
    private lateinit var grid: GridView
    private lateinit var emptyText: TextView
    private lateinit var libTitle: TextView
    private lateinit var chips: Map<Filter, TextView>
    private lateinit var tiktok: TikTokWeb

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

    private lateinit var obdStatus: TextView
    private lateinit var obdRpm: TextView
    private lateinit var obdSpeed: TextView
    private lateinit var obdCoolant: TextView
    private lateinit var obdBoost: TextView
    private lateinit var obdThrottle: TextView
    private lateinit var obdLoad: TextView
    private lateinit var obdIntake: TextView
    private lateinit var obdVolt: TextView

    private lateinit var player: Player
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var started = false
    private var onCarDisplay = false
    private var motionHeld = false
    private var filter = Filter.ALL
    private var shown: List<Library.Video> = emptyList()
    private val adapter = VideoAdapter()
    private var afterBt: (() -> Unit)? = null

    private val accent by lazy { ContextCompat.getColor(this, R.color.av_accent) }

    private val motionListener: () -> Unit = { updateDriveState() }

    private val obdListener = object : Obd.Listener {
        override fun onData(d: Obd.Data) { runOnUiThread { if (!isFinishing) updateObd(d) } }
        override fun onStatus(s: String) { runOnUiThread { if (!isFinishing) obdStatus.text = s } }
    }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateDriveState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateDriveState()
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
            if (added > 0) Toast.makeText(this, "$added Videos hinzugefügt", Toast.LENGTH_SHORT).show()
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
            else Toast.makeText(this, "Ohne Bluetooth-Berechtigung keine Auto-Daten.", Toast.LENGTH_LONG).show()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        player = PlayerHolder.get(this)
        // "Klang für alle Apps" wieder aufnehmen, falls eingeschaltet
        if (AudioFx.globalWanted(this)) GlobalFxService.start(this)

        homePanel = findViewById(R.id.homePanel)
        libraryPanel = findViewById(R.id.libraryPanel)
        playerPanel = findViewById(R.id.playerPanel)
        webPanel = findViewById(R.id.webPanel)
        webBar = findViewById(R.id.webBar)
        obdPanel = findViewById(R.id.obdPanel)
        panels = listOf(homePanel, libraryPanel, playerPanel, webPanel, obdPanel)

        playerView = findViewById(R.id.playerView)
        backButton = findViewById(R.id.backButton)
        playerFill = findViewById(R.id.playerFill)
        driveOverlay = findViewById(R.id.driveOverlay)
        driveText = findViewById(R.id.driveText)
        drivePlayPause = findViewById(R.id.drivePlayPause)
        webDesktop = findViewById(R.id.webDesktop)
        grid = findViewById(R.id.grid)
        emptyText = findViewById(R.id.emptyText)
        libTitle = findViewById(R.id.libTitle)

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

        obdStatus = findViewById(R.id.obdStatus)
        obdRpm = findViewById(R.id.obdRpm)
        obdSpeed = findViewById(R.id.obdSpeed)
        obdCoolant = findViewById(R.id.obdCoolant)
        obdBoost = findViewById(R.id.obdBoost)
        obdThrottle = findViewById(R.id.obdThrottle)
        obdLoad = findViewById(R.id.obdLoad)
        obdIntake = findViewById(R.id.obdIntake)
        obdVolt = findViewById(R.id.obdVolt)

        tiktok = TikTokWeb(
            this,
            findViewById<WebView>(R.id.webView),
            findViewById<FrameLayout>(R.id.webContainer)
        ) { fullscreen ->
            webBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
        }
        updateDesktopLabel()

        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        playerView.controllerShowTimeoutMs = 3_000
        playerView.setShowNextButton(true)
        playerView.setShowPreviousButton(true)
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                backButton.visibility = visibility
                playerFill.visibility = visibility
            }
        )
        applyPlayerFill()
        playerFill.setOnClickListener {
            val prefs = getSharedPreferences("settings", MODE_PRIVATE)
            prefs.edit().putBoolean("player_fill", !prefs.getBoolean("player_fill", false)).apply()
            applyPlayerFill()
        }

        // ---- Startmenü ----
        findViewById<View>(R.id.tileVideos).setOnClickListener { filter = Filter.ALL; showLibrary() }
        findViewById<View>(R.id.tileFavs).setOnClickListener { filter = Filter.FAVS; showLibrary() }
        findViewById<View>(R.id.tileTiktok).setOnClickListener { showTikTok() }
        findViewById<View>(R.id.tileKlang).setOnClickListener { EqDialog.show(this) }
        findViewById<View>(R.id.tileObd).setOnClickListener { showObd() }
        findViewById<View>(R.id.tileAdd).setOnClickListener { showAddMenu() }

        // ---- Videoliste ----
        chips = mapOf(
            Filter.ALL to findViewById<TextView>(R.id.chipAll),
            Filter.FAVS to findViewById<TextView>(R.id.chipFavs),
            Filter.RECENT to findViewById<TextView>(R.id.chipRecent),
            Filter.AZ to findViewById<TextView>(R.id.chipAz)
        )
        for ((f, chip) in chips) {
            chip.setOnClickListener {
                filter = f
                refreshList()
            }
        }
        findViewById<Button>(R.id.libBack).setOnClickListener { showHome() }
        findViewById<Button>(R.id.libAdd).setOnClickListener { showAddMenu() }

        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            PlayerHolder.playList(this, shown, position)
            showPlayer()
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            shown.getOrNull(position)?.let { showVideoMenu(it) }
            true
        }

        // ---- Player, TikTok, Auto-Daten, Fahrmodus ----
        backButton.setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.webBack).setOnClickListener { showHome() }
        findViewById<Button>(R.id.webReload).setOnClickListener { tiktok.reload() }
        webDesktop.setOnClickListener {
            tiktok.desktop = !tiktok.desktop
            updateDesktopLabel()
        }
        findViewById<Button>(R.id.obdBack).setOnClickListener { showHome() }
        findViewById<Button>(R.id.obdConnect).setOnClickListener { connectObd() }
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
        syncMotion()
        refreshAll()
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

    // ---------- Ansichten ----------

    private fun showOnly(target: View) {
        if (webPanel.visibility == View.VISIBLE && target !== webPanel) tiktok.pause()
        for (p in panels) p.visibility = if (p === target) View.VISIBLE else View.GONE
        backCallback.isEnabled = target !== homePanel
        if (target === playerPanel || target === webPanel) {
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

    private fun showPlayer() {
        showOnly(playerPanel)
    }

    private fun showTikTok() {
        if (player.isPlaying) player.pause()
        showOnly(webPanel)
        tiktok.resume()
        tiktok.openIfEmpty()
    }

    private fun showObd() {
        showOnly(obdPanel)
    }

    private fun refreshAll() {
        refreshHome()
        refreshList()
    }

    // ---------- Startmenü ----------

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
        homeStats.text = "${all.size} Videos  ·  ${favs.size} Favoriten"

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

    // ---------- Videoliste ----------

    private fun refreshList() {
        val all = Library.videos(this)
        shown = when (filter) {
            Filter.ALL -> all
            Filter.FAVS -> Library.favorites(this)
            Filter.RECENT -> Library.recent(this)
            Filter.AZ -> all.sortedBy { it.title.lowercase() }
        }
        libTitle.text = when (filter) {
            Filter.ALL -> "Alle Videos"
            Filter.FAVS -> "Favoriten"
            Filter.RECENT -> "Zuletzt gesehen"
            Filter.AZ -> "Videos A–Z"
        }
        for ((f, chip) in chips) {
            val on = f == filter
            chip.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
            chip.setTextColor(if (on) ContextCompat.getColor(this, R.color.av_bg) else Color.WHITE)
        }
        emptyText.text = when {
            all.isEmpty() -> "Noch keine Videos.\nTippe oben auf „+ Hinzufügen“."
            filter == Filter.FAVS -> "Noch keine Favoriten.\nTippe bei einem Video auf den Stern ☆."
            filter == Filter.RECENT -> "Noch nichts angesehen."
            else -> ""
        }
        emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun showVideoMenu(v: Library.Video) {
        val fav = Library.isFavorite(this, v.uri)
        AlertDialog.Builder(this)
            .setTitle(v.title)
            .setItems(
                arrayOf(
                    if (fav) "☆  Aus Favoriten entfernen" else "★  Zu Favoriten",
                    "✏  Umbenennen",
                    "🗑  Aus der Liste entfernen"
                )
            ) { _, which ->
                when (which) {
                    0 -> {
                        Library.toggleFavorite(this, v.uri)
                        refreshAll()
                    }
                    1 -> renameVideo(v)
                    2 -> confirmRemove(v)
                }
            }
            .show()
    }

    private fun renameVideo(v: Library.Video) {
        val input = EditText(this)
        input.setText(v.title)
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle("Umbenennen")
            .setView(input)
            .setPositiveButton("Speichern") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty()) {
                    Library.rename(this, v.uri, t)
                    refreshAll()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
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
                Toast.makeText(this, "Bitte Bluetooth am Handy einschalten.", Toast.LENGTH_LONG).show()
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
                .setItems(names) { _, which -> Obd.connect(this, devices[which], obdListener) }
                .show()
        }
    }

    private fun readDtc() {
        if (!Obd.isConnected) {
            Toast.makeText(this, "Erst verbinden.", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Lese Fehlercodes …", Toast.LENGTH_SHORT).show()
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
    }

    // ---------- Speicherzugriff (auch versteckte / .nomedia-Videos) ----------

    /** Prüft „Zugriff auf alle Dateien“ und fragt ihn sonst an. */
    private fun ensureStorageAccess(): Boolean {
        if (Storage.hasAccess(this)) return true
        if (Build.VERSION.SDK_INT >= 30) {
            Toast.makeText(
                this,
                "Bitte „Zugriff auf alle Dateien“ für AutoVideo erlauben, dann zurück und nochmal tippen.",
                Toast.LENGTH_LONG
            ).show()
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
        Toast.makeText(this, "Suche Videos …", Toast.LENGTH_SHORT).show()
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
        if (!::player.isInitialized) return
        val inPlayer = playerPanel.visibility == View.VISIBLE
        val inWeb = webPanel.visibility == View.VISIBLE
        val block = onCarDisplay && !MotionState.parked
        if (block && (inPlayer || inWeb)) {
            if (inPlayer) playerView.hideController()
            val title = if (inWeb) "TikTok"
            else player.currentMediaItem?.mediaMetadata?.title?.toString()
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
            v.findViewById<TextView>(R.id.subtitle).text = when {
                pos > 0 -> "Weiter bei " + format(pos)
                Library.lastPlayed(ctx, video.uri) > 0 -> "Angesehen"
                else -> "Neu"
            }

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
                Toast.makeText(
                    ctx, if (now) "Zu Favoriten hinzugefügt" else "Aus Favoriten entfernt",
                    Toast.LENGTH_SHORT
                ).show()
                if (filter == Filter.FAVS) refreshList() else notifyDataSetChanged()
            }

            setThumb(v.findViewById(R.id.thumb), video.uri) { notifyDataSetChanged() }
            return v
        }
    }
}
