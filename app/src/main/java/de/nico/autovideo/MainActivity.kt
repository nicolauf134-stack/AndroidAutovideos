package de.nico.autovideo

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothDevice
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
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
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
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

/**
 * Eine Activity für Handy und Auto-Display (wie AA Browser).
 * Im Auto wird das Bild während der Fahrt abgedeckt, der Ton läuft weiter.
 */
@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private lateinit var libraryPanel: LinearLayout
    private lateinit var playerPanel: View
    private lateinit var webPanel: View
    private lateinit var webBar: View
    private lateinit var obdPanel: View
    private lateinit var playerView: PlayerView
    private lateinit var backButton: Button
    private lateinit var playerFill: Button
    private lateinit var driveOverlay: View
    private lateinit var driveText: TextView
    private lateinit var drivePlayPause: Button
    private lateinit var webDesktop: Button
    private lateinit var grid: GridView
    private lateinit var emptyText: TextView
    private lateinit var tiktok: TikTokWeb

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
    private var videos: List<Library.Video> = emptyList()
    private val adapter = VideoAdapter()
    private var afterBt: (() -> Unit)? = null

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
            showLibrary()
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
            Library.addAll(this, items)
            refreshList()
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

        libraryPanel = findViewById(R.id.libraryPanel)
        playerPanel = findViewById(R.id.playerPanel)
        webPanel = findViewById(R.id.webPanel)
        webBar = findViewById(R.id.webBar)
        obdPanel = findViewById(R.id.obdPanel)
        playerView = findViewById(R.id.playerView)
        backButton = findViewById(R.id.backButton)
        playerFill = findViewById(R.id.playerFill)
        driveOverlay = findViewById(R.id.driveOverlay)
        driveText = findViewById(R.id.driveText)
        drivePlayPause = findViewById(R.id.drivePlayPause)
        webDesktop = findViewById(R.id.webDesktop)
        grid = findViewById(R.id.grid)
        emptyText = findViewById(R.id.emptyText)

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

        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            PlayerHolder.playIndex(this, position)
            showPlayer()
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            confirmRemove(position)
            true
        }

        findViewById<Button>(R.id.tiktokButton).setOnClickListener { showTikTok() }
        findViewById<Button>(R.id.klangButton).setOnClickListener { showEq() }
        findViewById<Button>(R.id.obdButton).setOnClickListener { showObd() }
        findViewById<Button>(R.id.addButton).setOnClickListener {
            pickVideos.launch(arrayOf("video/*"))
        }
        findViewById<Button>(R.id.addFolderButton).setOnClickListener {
            if (ensureStorageAccess()) browse(Storage.root())
        }
        findViewById<Button>(R.id.scanButton).setOnClickListener {
            if (ensureStorageAccess()) {
                AlertDialog.Builder(this)
                    .setTitle("Ganzes Handy durchsuchen?")
                    .setMessage("Findet alle Videos, auch versteckte, solche in .nomedia-Ordnern und Dateien ohne Endung, und fügt sie der Liste hinzu.")
                    .setPositiveButton("Suchen") { _, _ -> importFolder(Storage.root()) }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
        }
        backButton.setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.webBack).setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.webReload).setOnClickListener { tiktok.reload() }
        webDesktop.setOnClickListener {
            tiktok.desktop = !tiktok.desktop
            updateDesktopLabel()
        }
        findViewById<Button>(R.id.obdBack).setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.obdConnect).setOnClickListener { connectObd() }
        findViewById<Button>(R.id.obdDtc).setOnClickListener { readDtc() }
        findViewById<Button>(R.id.driveBack).setOnClickListener { showLibrary() }
        drivePlayPause.setOnClickListener { PlayerHolder.togglePlay(this) }

        onBackPressedDispatcher.addCallback(this, backCallback)

        onCarDisplay = isOnCarDisplay()
        if (!onCarDisplay) requestNeededPermissions()

        // Läuft schon ein Video (z. B. vom Handy gestartet), direkt den Player zeigen
        if (player.mediaItemCount > 0 && player.isPlaying) showPlayer() else showLibrary()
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
        refreshList()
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

    // ---------- Klang (Equalizer) ----------

    private fun showEq() {
        if (!AudioFx.isAvailable(this)) {
            Toast.makeText(this, "Equalizer wird auf diesem Gerät nicht unterstützt.", Toast.LENGTH_LONG).show()
            return
        }
        val ctx = this
        val dp = resources.displayMetrics.density
        fun d(v: Int) = (v * dp).toInt()

        val root = LinearLayout(ctx)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(d(16), d(8), d(16), d(8))

        val enable = CheckBox(ctx)
        enable.text = "Klang-Effekte an"
        enable.isChecked = AudioFx.enabled
        enable.setOnCheckedChangeListener { _, c -> AudioFx.setEnabled(ctx, c) }
        root.addView(enable)

        data class Def(
            val label: String, val min: Int, val max: Int, val unit: String,
            val get: () -> Int, val set: (Int) -> Unit
        )
        val defs = listOf(
            Def("Subwoofer", 0, 100, " %", { AudioFx.subPct(ctx) }, { AudioFx.setSubPct(ctx, it) }),
            Def("Tiefen", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.bassDb(ctx) }, { AudioFx.setBassDb(ctx, it) }),
            Def("Mitten", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.midDb(ctx) }, { AudioFx.setMidDb(ctx, it) }),
            Def("Höhen", AudioFx.TONE_MIN, AudioFx.TONE_MAX, " dB", { AudioFx.trebleDb(ctx) }, { AudioFx.setTrebleDb(ctx, it) }),
            Def("Bass-Boost", 0, 1000, "", { AudioFx.bassBoost(ctx) }, { AudioFx.setBassBoost(ctx, it) })
        )
        val labels = ArrayList<TextView>()
        val bars = ArrayList<SeekBar>()

        val presetLabel = TextView(ctx)
        presetLabel.text = "Presets"
        presetLabel.setPadding(0, d(8), 0, d(4))
        root.addView(presetLabel)
        val presetScroll = HorizontalScrollView(ctx)
        val presetRow = LinearLayout(ctx)
        presetRow.orientation = LinearLayout.HORIZONTAL
        for (p in AudioFx.presets) {
            val b = Button(ctx)
            b.text = p.label
            b.setOnClickListener {
                AudioFx.applyPreset(ctx, p.id)
                enable.isChecked = true
                for (i in defs.indices) {
                    val v = defs[i].get()
                    bars[i].progress = (v - defs[i].min).coerceIn(0, defs[i].max - defs[i].min)
                    labels[i].text = defs[i].label + ": " + v + defs[i].unit
                }
            }
            presetRow.addView(b)
        }
        presetScroll.addView(presetRow)
        root.addView(presetScroll)

        val tuneLabel = TextView(ctx)
        tuneLabel.text = "Selbst einstellen"
        tuneLabel.setPadding(0, d(12), 0, d(4))
        root.addView(tuneLabel)

        for (def in defs) {
            val t = TextView(ctx)
            t.text = def.label + ": " + def.get() + def.unit
            root.addView(t)
            labels.add(t)
            val sb = SeekBar(ctx)
            sb.max = def.max - def.min
            sb.progress = (def.get() - def.min).coerceIn(0, def.max - def.min)
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val value = def.min + p
                    t.text = def.label + ": " + value + def.unit
                    if (fromUser) {
                        def.set(value)
                        enable.isChecked = true
                    }
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            root.addView(sb)
            bars.add(sb)
        }

        val scroll = ScrollView(ctx)
        scroll.addView(root)
        AlertDialog.Builder(ctx)
            .setTitle("Klang")
            .setView(scroll)
            .setPositiveButton("Fertig", null)
            .show()
    }

    // ---------- Auto-Daten (OBD2) ----------

    private fun showObd() {
        if (webPanel.visibility == View.VISIBLE) tiktok.pause()
        libraryPanel.visibility = View.GONE
        playerPanel.visibility = View.GONE
        webPanel.visibility = View.GONE
        obdPanel.visibility = View.VISIBLE
        backCallback.isEnabled = true
        updateDriveState()
    }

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
        obdRpm.text = "Drehzahl: " + s(d.rpm, "U/min")
        obdSpeed.text = "Tempo: " + s(d.speed, "km/h")
        obdCoolant.text = "Kühlwasser: " + s(d.coolant, "°C")
        val boost = d.mapKpa?.let { it - 101 }
        obdBoost.text = "Ladedruck: " + (
            if (d.mapKpa == null) "—"
            else "${d.mapKpa} kPa" + (if (boost != null && boost > 0) "  (+$boost)" else "")
            )
        obdThrottle.text = "Gaspedal: " + s(d.throttle, "%")
        obdLoad.text = "Motorlast: " + s(d.load, "%")
        obdIntake.text = "Ansaugluft: " + s(d.intakeTemp, "°C")
        obdVolt.text = "Spannung: " + (d.voltage ?: "—")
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
                refreshList()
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

    // ---------- Ansichten ----------

    private fun showPlayer() {
        if (webPanel.visibility == View.VISIBLE) tiktok.pause()
        libraryPanel.visibility = View.GONE
        webPanel.visibility = View.GONE
        obdPanel.visibility = View.GONE
        playerPanel.visibility = View.VISIBLE
        backCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateDriveState()
    }

    private fun showTikTok() {
        if (player.isPlaying) player.pause()
        libraryPanel.visibility = View.GONE
        playerPanel.visibility = View.GONE
        obdPanel.visibility = View.GONE
        webPanel.visibility = View.VISIBLE
        backCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tiktok.resume()
        tiktok.openIfEmpty()
        updateDriveState()
    }

    private fun showLibrary() {
        if (webPanel.visibility == View.VISIBLE) tiktok.pause()
        playerPanel.visibility = View.GONE
        webPanel.visibility = View.GONE
        obdPanel.visibility = View.GONE
        libraryPanel.visibility = View.VISIBLE
        backCallback.isEnabled = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshList()
        updateDriveState()
    }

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

    private fun refreshList() {
        videos = Library.videos(this)
        emptyText.visibility = if (videos.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun confirmRemove(position: Int) {
        val video = videos.getOrNull(position) ?: return
        AlertDialog.Builder(this)
            .setTitle("Video entfernen?")
            .setMessage(video.title + "\n\nDie Datei selbst bleibt auf dem Handy.")
            .setPositiveButton("Entfernen") { _, _ ->
                Library.remove(this, video.uri)
                refreshList()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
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
        override fun getCount(): Int = videos.size
        override fun getItem(position: Int): Any = videos[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: layoutInflater.inflate(R.layout.item_video, parent, false)
            val video = videos[position]
            v.findViewById<TextView>(R.id.title).text = video.title
            val pos = Library.position(this@MainActivity, video.uri)
            v.findViewById<TextView>(R.id.subtitle).text =
                if (pos > 0) "Weiter bei " + format(pos) else ""
            val img = v.findViewById<ImageView>(R.id.thumb)
            val bmp = Thumbs.get(this@MainActivity, video.uri) { notifyDataSetChanged() }
            if (bmp != null) img.setImageBitmap(bmp) else img.setImageDrawable(null)
            return v
        }
    }
}
