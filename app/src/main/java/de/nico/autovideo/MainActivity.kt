package de.nico.autovideo

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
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
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

/**
 * Eine Activity für Handy und Auto-Display (wie AA Browser).
 * Im Auto wird das Bild während der Fahrt abgedeckt, der Ton läuft weiter.
 */
@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    companion object {
        private const val TAB_ALL = 0
        private const val TAB_FAV = 1
        private const val TAB_RECENT = 2

        private val RESIZE_NAMES = arrayOf(
            "Anpassen (ganzes Bild)",
            "Füllen (bis zum Rand, Ränder abgeschnitten)",
            "Strecken (ganzer Bildschirm, verzerrt)",
            "Volle Breite",
            "Volle Höhe"
        )
        private val RESIZE_SHORT = arrayOf("Anpassen", "Füllen", "Strecken", "Breite", "Höhe")
        private val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_WIDTH,
            AspectRatioFrameLayout.RESIZE_MODE_FIXED_HEIGHT
        )

        private val SPEEDS = floatArrayOf(0.75f, 1f, 1.25f, 1.5f, 2f)
        private val SPEED_NAMES = arrayOf("0,75×", "1×", "1,25×", "1,5×", "2×")

        private const val BROWSER_HOME = "https://www.google.com"
        private val DEFAULT_BOOKMARKS = listOf(
            "Google" to "https://www.google.com",
            "YouTube" to "https://m.youtube.com",
            "TikTok" to "https://www.tiktok.com/foryou",
            "Twitch" to "https://m.twitch.tv",
            "Wikipedia" to "https://de.m.wikipedia.org"
        )
    }

    private lateinit var libraryPanel: LinearLayout
    private lateinit var playerPanel: View
    private lateinit var webPanel: View
    private lateinit var webBar: View
    private lateinit var browserPanel: View
    private lateinit var browserBar: View
    private lateinit var browserUrl: EditText
    private lateinit var playerView: PlayerView
    private lateinit var playerTopBar: View
    private lateinit var playerTitle: TextView
    private lateinit var playerFav: Button
    private lateinit var playerSpeed: Button
    private lateinit var playerFill: Button
    private lateinit var driveOverlay: View
    private lateinit var driveText: TextView
    private lateinit var drivePlayPause: Button
    private lateinit var webDesktop: Button
    private lateinit var webFill: Button
    private lateinit var grid: GridView
    private lateinit var emptyText: TextView
    private lateinit var countText: TextView
    private lateinit var tabAll: TextView
    private lateinit var tabFav: TextView
    private lateinit var tabRecent: TextView
    private lateinit var menuOverlay: View
    private lateinit var menuCard: View
    private lateinit var menuTitle: TextView
    private lateinit var menuMessage: TextView
    private lateinit var menuItems: LinearLayout
    private lateinit var tiktok: WebScreen
    private lateinit var browser: WebScreen

    private lateinit var player: Player
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var started = false
    private var onCarDisplay = false
    private var motionHeld = false
    private var shown: List<Library.Video> = emptyList()
    private var favCache: Set<String> = emptySet()
    private val adapter = VideoAdapter()

    private val motionListener: () -> Unit = { updateDriveState() }

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateDriveState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            updateDriveState()
            updatePlayerInfo()
        }
    }

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            if (menuOverlay.visibility == View.VISIBLE) {
                hideMenu()
                return
            }
            if (webPanel.visibility == View.VISIBLE && tiktok.goBack()) return
            if (browserPanel.visibility == View.VISIBLE && browser.goBack()) return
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

    private fun prefs() = getSharedPreferences("settings", MODE_PRIVATE)

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics)
            .toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        player = PlayerHolder.get(this)

        libraryPanel = findViewById(R.id.libraryPanel)
        playerPanel = findViewById(R.id.playerPanel)
        webPanel = findViewById(R.id.webPanel)
        webBar = findViewById(R.id.webBar)
        browserPanel = findViewById(R.id.browserPanel)
        browserBar = findViewById(R.id.browserBar)
        browserUrl = findViewById(R.id.browserUrl)
        playerView = findViewById(R.id.playerView)
        playerTopBar = findViewById(R.id.playerTopBar)
        playerTitle = findViewById(R.id.playerTitle)
        playerFav = findViewById(R.id.playerFav)
        playerSpeed = findViewById(R.id.playerSpeed)
        playerFill = findViewById(R.id.playerFill)
        driveOverlay = findViewById(R.id.driveOverlay)
        driveText = findViewById(R.id.driveText)
        drivePlayPause = findViewById(R.id.drivePlayPause)
        webDesktop = findViewById(R.id.webDesktop)
        webFill = findViewById(R.id.webFill)
        grid = findViewById(R.id.grid)
        emptyText = findViewById(R.id.emptyText)
        countText = findViewById(R.id.countText)
        tabAll = findViewById(R.id.tabAll)
        tabFav = findViewById(R.id.tabFav)
        tabRecent = findViewById(R.id.tabRecent)
        menuOverlay = findViewById(R.id.menuOverlay)
        menuCard = findViewById(R.id.menuCard)
        menuTitle = findViewById(R.id.menuTitle)
        menuMessage = findViewById(R.id.menuMessage)
        menuItems = findViewById(R.id.menuItems)
        menuOverlay.setOnClickListener { hideMenu() }

        // ---- TikTok ----
        tiktok = WebScreen(
            this,
            findViewById<WebView>(R.id.webView),
            findViewById<FrameLayout>(R.id.webContainer),
            home = "https://www.tiktok.com/foryou",
            key = "tiktok",
            autoRecover = true,
            onFullscreenChanged = { fullscreen ->
                webBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
            }
        )
        findViewById<Button>(R.id.webBack).setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.webReload).setOnClickListener { tiktok.reload() }
        webDesktop.setOnClickListener {
            tiktok.desktop = !tiktok.desktop
            updateWebLabels()
        }
        webFill.setOnClickListener { chooseWebFill(tiktok) }

        // ---- Browser ----
        browser = WebScreen(
            this,
            findViewById<WebView>(R.id.browserView),
            findViewById<FrameLayout>(R.id.browserContainer),
            home = BROWSER_HOME,
            key = "browser",
            autoRecover = false,
            onFullscreenChanged = { fullscreen ->
                browserBar.visibility = if (fullscreen) View.GONE else View.VISIBLE
            },
            onUrlChanged = { url ->
                if (!browserUrl.hasFocus()) browserUrl.setText(url ?: "")
            }
        )
        findViewById<Button>(R.id.browserBack).setOnClickListener { showLibrary() }
        findViewById<Button>(R.id.browserPrev).setOnClickListener {
            if (!browser.goBack()) showLibrary()
        }
        findViewById<Button>(R.id.browserGo).setOnClickListener { browserGo() }
        findViewById<Button>(R.id.browserMenu).setOnClickListener { browserMenu() }
        browserUrl.setOnEditorActionListener { _, actionId, event ->
            val enter = event != null && event.keyCode == KeyEvent.KEYCODE_ENTER &&
                event.action == KeyEvent.ACTION_DOWN
            if (actionId == EditorInfo.IME_ACTION_GO || enter) {
                browserGo()
                true
            } else {
                false
            }
        }
        updateWebLabels()

        // ---- Player ----
        playerView.setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        playerView.controllerShowTimeoutMs = 3_000
        playerView.setShowNextButton(true)
        playerView.setShowPreviousButton(true)
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility ->
                playerTopBar.visibility = visibility
            }
        )
        findViewById<Button>(R.id.backButton).setOnClickListener { showLibrary() }
        playerFav.setOnClickListener {
            val id = player.currentMediaItem?.mediaId ?: return@setOnClickListener
            val fav = Library.toggleFavorite(this, id)
            toast(if (fav) "Zu Favoriten hinzugefügt" else "Aus Favoriten entfernt")
            updatePlayerInfo()
        }
        playerSpeed.setOnClickListener { chooseSpeed() }
        playerFill.setOnClickListener { choosePlayerFill() }
        applyPlayerFill()
        applySpeed()

        // ---- Liste ----
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ ->
            PlayerHolder.playList(this, shown, position)
            applySpeed()
            showPlayer()
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            videoMenu(position)
            true
        }
        tabAll.setOnClickListener { setTab(TAB_ALL) }
        tabFav.setOnClickListener { setTab(TAB_FAV) }
        tabRecent.setOnClickListener { setTab(TAB_RECENT) }

        findViewById<Button>(R.id.tiktokButton).setOnClickListener { showTikTok() }
        findViewById<Button>(R.id.browserButton).setOnClickListener { showBrowser() }
        findViewById<Button>(R.id.addButton).setOnClickListener { addMenu() }
        findViewById<Button>(R.id.driveBack).setOnClickListener { showLibrary() }
        drivePlayPause.setOnClickListener { PlayerHolder.togglePlay(this) }

        onBackPressedDispatcher.addCallback(this, backCallback)

        onCarDisplay = isOnCarDisplay()
        applyDisplayLayout()
        if (!onCarDisplay) requestNeededPermissions()

        // Läuft schon ein Video (z. B. vom Handy gestartet), direkt den Player zeigen
        if (player.mediaItemCount > 0 && player.isPlaying) showPlayer() else showLibrary()
    }

    override fun onStart() {
        super.onStart()
        started = true
        onCarDisplay = isOnCarDisplay()
        applyDisplayLayout()
        playerView.player = player
        player.addListener(playerListener)
        // Verbindet sich mit dem Wiedergabe-Dienst, damit der Ton im Hintergrund weiterläuft
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        syncMotion()
        refreshList()
        updatePlayerInfo()
        updateDriveState()
    }

    override fun onResume() {
        super.onResume()
        if (webPanel.visibility == View.VISIBLE) tiktok.resume()
        if (browserPanel.visibility == View.VISIBLE) browser.resume()
    }

    override fun onStop() {
        started = false
        syncMotion()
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
        applyDisplayLayout()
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

    /** Im Auto größere Kacheln und Schrift, am Handy kompakter. */
    private fun applyDisplayLayout() {
        grid.columnWidth = dp(if (onCarDisplay) 230 else 165)
        val h = dp(if (onCarDisplay) 56 else 44)
        for (id in intArrayOf(R.id.tiktokButton, R.id.browserButton, R.id.addButton)) {
            findViewById<Button>(id).minHeight = h
        }
        adapter.notifyDataSetChanged()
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

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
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

    private fun addMenu() {
        showMenu(
            "Videos hinzufügen",
            listOf(
                "🎞  Einzelne Videos auswählen",
                "📁  Ordner auswählen (auch versteckte)",
                "🔍  Ganzes Handy durchsuchen",
                "Abbrechen"
            )
        ) { which ->
            when (which) {
                0 -> pickVideos.launch(arrayOf("video/*"))
                1 -> if (ensureStorageAccess()) browse(Storage.root())
                2 -> if (ensureStorageAccess()) {
                    showMenu(
                        "Ganzes Handy durchsuchen?",
                        listOf("🔍  Suchen", "Abbrechen"),
                        message = "Findet alle Videos, auch versteckte, solche in .nomedia-Ordnern und Dateien ohne Endung, und fügt sie der Liste hinzu."
                    ) { if (it == 0) importFolder(Storage.root()) }
                }
            }
        }
    }

    /** Eigene Ordnerauswahl, die auch versteckte Ordner zeigt. */
    private fun browse(dir: File) {
        val root = Storage.root()
        val subs = Storage.subfolders(dir)
        val atRoot = dir.absolutePath == root.absolutePath
        val count = Storage.videoCount(dir)
        val labels = ArrayList<String>()
        labels.add("✓  Diesen Ordner übernehmen ($count Videos direkt hier)")
        if (!atRoot) labels.add("⬆  Eine Ebene höher")
        for (sub in subs) labels.add("📁  " + sub.name)
        labels.add("Abbrechen")
        val path = dir.absolutePath.removePrefix(root.absolutePath).ifEmpty { "/" }
        val offset = if (atRoot) 1 else 2
        showMenu(path, labels) { which ->
            when {
                which == 0 -> importFolder(dir)
                !atRoot && which == 1 -> browse(dir.parentFile ?: root)
                which - offset in subs.indices -> browse(subs[which - offset])
            }
        }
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
                    showMenu("Suche fertig", listOf("OK"), message = msg) {}
                }
            }
        }.start()
    }

    // ---------- Eingebautes Menü ----------

    /**
     * Auswahlmenü direkt in der App-Oberfläche. Ersetzt Dialogfenster: Die erscheinen
     * auf dem Auto-Bildschirm als eigenes Fenster und reagieren dort oft nicht auf Berührungen.
     */
    private fun showMenu(
        title: String,
        items: List<String>,
        checked: Int = -1,
        message: CharSequence? = null,
        onPick: (Int) -> Unit
    ) {
        menuTitle.text = title
        menuTitle.visibility = if (title.isEmpty()) View.GONE else View.VISIBLE
        menuMessage.text = message ?: ""
        menuMessage.visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
        menuItems.removeAllViews()
        val minH = dp(if (onCarDisplay) 56 else 48)
        items.forEachIndexed { i, label ->
            val b = Button(this)
            b.text = if (i == checked) "✓  $label" else label
            b.isAllCaps = false
            b.gravity = Gravity.CENTER_VERTICAL or Gravity.START
            b.minHeight = minH
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (onCarDisplay) 18f else 16f)
            if (i == checked) b.setBackgroundResource(R.drawable.bg_button_accent)
            b.setOnClickListener {
                hideMenu()
                onPick(i)
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (i > 0) lp.topMargin = dp(6)
            menuItems.addView(b, lp)
        }
        // Auf breiten Auto-Bildschirmen nicht über die ganze Breite
        val maxW = dp(560)
        val lp = menuCard.layoutParams
        val avail = resources.displayMetrics.widthPixels - dp(40)
        lp.width = if (avail > maxW) maxW else ViewGroup.LayoutParams.MATCH_PARENT
        menuCard.layoutParams = lp
        menuOverlay.visibility = View.VISIBLE
        backCallback.isEnabled = true
    }

    private fun hideMenu() {
        if (menuOverlay.visibility != View.VISIBLE) return
        menuOverlay.visibility = View.GONE
        backCallback.isEnabled = libraryPanel.visibility != View.VISIBLE
    }

    // ---------- Ansichten ----------

    private fun pauseWebs() {
        if (webPanel.visibility == View.VISIBLE) tiktok.pause()
        if (browserPanel.visibility == View.VISIBLE) browser.pause()
    }

    private fun showOnly(panel: View) {
        hideMenu()
        for (p in listOf<View>(libraryPanel, playerPanel, webPanel, browserPanel)) {
            p.visibility = if (p === panel) View.VISIBLE else View.GONE
        }
    }

    private fun showPlayer() {
        pauseWebs()
        showOnly(playerPanel)
        backCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updatePlayerInfo()
        updateDriveState()
    }

    private fun showTikTok() {
        if (player.isPlaying) player.pause()
        if (browserPanel.visibility == View.VISIBLE) browser.pause()
        showOnly(webPanel)
        backCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        tiktok.resume()
        tiktok.openIfEmpty()
        updateDriveState()
    }

    private fun showBrowser() {
        if (player.isPlaying) player.pause()
        if (webPanel.visibility == View.VISIBLE) tiktok.pause()
        showOnly(browserPanel)
        backCallback.isEnabled = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        browser.resume()
        browser.openIfEmpty()
        updateDriveState()
    }

    private fun showLibrary() {
        pauseWebs()
        hideKeyboard()
        showOnly(libraryPanel)
        backCallback.isEnabled = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        refreshList()
        updateDriveState()
    }

    // ---------- Player: Favorit, Tempo, Bildformat ----------

    private fun updatePlayerInfo() {
        val item = player.currentMediaItem
        playerTitle.text = item?.mediaMetadata?.title ?: ""
        val fav = item != null && Library.isFavorite(this, item.mediaId)
        playerFav.text = if (fav) "★" else "☆"
        playerFav.setTextColor(
            ContextCompat.getColor(this, if (fav) R.color.accent else R.color.text)
        )
    }

    private fun playerResizeIndex(): Int {
        val p = prefs()
        if (!p.contains("player_resize") && p.getBoolean("player_fill", false)) return 1
        return p.getInt("player_resize", 0).coerceIn(0, RESIZE_MODES.size - 1)
    }

    private fun applyPlayerFill() {
        val i = playerResizeIndex()
        playerView.resizeMode = RESIZE_MODES[i]
        playerFill.text = "Bild: " + RESIZE_SHORT[i]
    }

    private fun choosePlayerFill() {
        showMenu("Bildformat", RESIZE_NAMES.toList(), checked = playerResizeIndex()) { which ->
            prefs().edit().putInt("player_resize", which).apply()
            applyPlayerFill()
        }
    }

    private fun speedIndex(): Int = prefs().getInt("player_speed", 1).coerceIn(0, SPEEDS.size - 1)

    private fun applySpeed() {
        val i = speedIndex()
        player.setPlaybackSpeed(SPEEDS[i])
        playerSpeed.text = SPEED_NAMES[i]
    }

    private fun chooseSpeed() {
        showMenu("Tempo", SPEED_NAMES.toList(), checked = speedIndex()) { which ->
            prefs().edit().putInt("player_speed", which).apply()
            applySpeed()
        }
    }

    // ---------- TikTok / Browser ----------

    private fun updateWebLabels() {
        webDesktop.text = if (tiktok.desktop) "Ansicht: Desktop" else "Ansicht: Handy"
        webFill.text = "Bild: " + WebScreen.FILL_SHORT[tiktok.fillMode]
    }

    private fun chooseWebFill(screen: WebScreen) {
        showMenu("Bildgröße der Videos", WebScreen.FILL_NAMES.toList(), checked = screen.fillMode) { which ->
            screen.fillMode = which
            updateWebLabels()
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(browserUrl.windowToken, 0)
        browserUrl.clearFocus()
    }

    /** Adresse öffnen oder – wenn es keine Adresse ist – bei Google suchen. */
    private fun browserGo() {
        val text = browserUrl.text.toString().trim()
        if (text.isEmpty()) return
        val url = when {
            text.startsWith("http://") || text.startsWith("https://") -> text
            !text.contains(' ') && text.contains('.') -> "https://$text"
            else -> "https://www.google.com/search?q=" + URLEncoder.encode(text, "UTF-8")
        }
        hideKeyboard()
        browser.load(url)
    }

    private fun bookmarks(): MutableList<Pair<String, String>> {
        val p = prefs()
        if (!p.getBoolean("bookmarks_seeded", false)) {
            saveBookmarks(DEFAULT_BOOKMARKS)
            p.edit().putBoolean("bookmarks_seeded", true).apply()
        }
        val out = ArrayList<Pair<String, String>>()
        val arr = try {
            JSONArray(p.getString("bookmarks", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(o.optString("t") to o.optString("u"))
        }
        return out
    }

    private fun saveBookmarks(list: List<Pair<String, String>>) {
        val arr = JSONArray()
        for ((t, u) in list) arr.put(JSONObject().put("t", t).put("u", u))
        prefs().edit().putString("bookmarks", arr.toString()).apply()
    }

    private fun showBookmarks() {
        val list = bookmarks()
        if (list.isEmpty()) {
            toast("Noch keine Lesezeichen")
            return
        }
        showMenu("Lesezeichen", list.map { "★  " + it.first } + "Schließen") { which ->
            if (which in list.indices) browser.load(list[which].second)
        }
    }

    private fun addBookmark() {
        val url = browser.currentUrl()
        if (url.isNullOrEmpty() || url.startsWith("about:")) return
        val title = browser.currentTitle()?.takeIf { it.isNotBlank() } ?: url
        val list = bookmarks()
        if (list.none { it.second == url }) {
            list.add(title to url)
            saveBookmarks(list)
        }
        toast("Lesezeichen gespeichert")
    }

    private fun deleteBookmarks() {
        val list = bookmarks()
        if (list.isEmpty()) {
            toast("Keine Lesezeichen mehr")
            return
        }
        showMenu(
            "Lesezeichen löschen",
            list.map { "✕  " + it.first } + "Fertig",
            message = "Antippen zum Löschen."
        ) { which ->
            if (which in list.indices) {
                list.removeAt(which)
                saveBookmarks(list)
                deleteBookmarks()
            }
        }
    }

    private fun browserMenu() {
        val items = listOf(
            "★  Lesezeichen",
            "＋  Diese Seite als Lesezeichen speichern",
            "✕  Lesezeichen löschen …",
            "↻  Neu laden",
            "⌂  Startseite (Google)",
            "🖥  Ansicht: " + if (browser.desktop) "Desktop → Handy" else "Handy → Desktop",
            "▣  Bildgröße der Videos: " + WebScreen.FILL_SHORT[browser.fillMode],
            "Schließen"
        )
        showMenu("Browser", items) { which ->
            when (which) {
                0 -> showBookmarks()
                1 -> addBookmark()
                2 -> deleteBookmarks()
                3 -> browser.reload()
                4 -> browser.load(BROWSER_HOME)
                5 -> browser.desktop = !browser.desktop
                6 -> chooseWebFill(browser)
            }
        }
    }

    // ---------- Fahrmodus ----------

    /** Im Auto während der Fahrt: Bild abdecken, Ton läuft weiter. */
    private fun updateDriveState() {
        if (!::player.isInitialized) return
        val inPlayer = playerPanel.visibility == View.VISIBLE
        val inTikTok = webPanel.visibility == View.VISIBLE
        val inBrowser = browserPanel.visibility == View.VISIBLE
        val block = onCarDisplay && !MotionState.parked
        if (block && (inPlayer || inTikTok || inBrowser)) {
            if (inPlayer) playerView.hideController()
            val title = when {
                inTikTok -> "TikTok"
                inBrowser -> "Browser"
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

    // ---------- Liste ----------

    private fun currentTab(): Int = prefs().getInt("lib_tab", TAB_ALL)

    private fun setTab(tab: Int) {
        prefs().edit().putInt("lib_tab", tab).apply()
        refreshList()
    }

    private fun refreshList() {
        val all = Library.videos(this)
        val tab = currentTab()
        favCache = Library.favorites(this)
        shown = when (tab) {
            TAB_FAV -> all.filter { it.uri in favCache }
            TAB_RECENT -> all
                .map { it to Library.lastPlayed(this, it.uri) }
                .filter { it.second > 0L }
                .sortedByDescending { it.second }
                .map { it.first }
            else -> all
        }
        tabAll.isSelected = tab == TAB_ALL
        tabFav.isSelected = tab == TAB_FAV
        tabRecent.isSelected = tab == TAB_RECENT
        countText.text = if (shown.size == 1) "1 Video" else "${shown.size} Videos"
        emptyText.text = when {
            all.isEmpty() ->
                "Noch keine Videos.\n\nTippe auf „+ Videos“: einzelne Videos, einen Ordner (auch versteckte) oder das ganze Handy durchsuchen."
            tab == TAB_FAV ->
                "Noch keine Favoriten.\n\nTippe auf den Stern ☆ an einem Video, um es hier zu sammeln."
            tab == TAB_RECENT -> "Noch nichts angesehen."
            else -> ""
        }
        emptyText.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        adapter.notifyDataSetChanged()
    }

    private fun videoMenu(position: Int) {
        val video = shown.getOrNull(position) ?: return
        val fav = video.uri in favCache
        showMenu(
            video.title,
            listOf(
                if (fav) "☆  Aus Favoriten entfernen" else "★  Zu Favoriten",
                "▶  Von vorne abspielen",
                "✕  Aus der Liste entfernen",
                "Abbrechen"
            )
        ) { which ->
            when (which) {
                0 -> {
                    Library.toggleFavorite(this, video.uri)
                    refreshList()
                }
                1 -> {
                    PlayerHolder.playList(this, shown, position, fromStart = true)
                    applySpeed()
                    showPlayer()
                }
                2 -> confirmRemove(video)
            }
        }
    }

    private fun confirmRemove(video: Library.Video) {
        showMenu(
            "Video entfernen?",
            listOf("✕  Entfernen", "Abbrechen"),
            message = video.title + "\n\nDie Datei selbst bleibt auf dem Handy."
        ) { which ->
            if (which == 0) {
                Library.remove(this, video.uri)
                refreshList()
            }
        }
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
            v.clipToOutline = true
            val video = shown[position]

            val frame = v.findViewById<View>(R.id.thumbFrame)
            val h = dp(if (onCarDisplay) 140 else 108)
            if (frame.layoutParams.height != h) {
                frame.layoutParams.height = h
                frame.requestLayout()
            }

            val title = v.findViewById<TextView>(R.id.title)
            title.text = video.title
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (onCarDisplay) 17f else 14f)

            val pos = Library.position(this@MainActivity, video.uri)
            val badge = v.findViewById<TextView>(R.id.badge)
            if (pos > 0) {
                badge.text = "Weiter bei " + format(pos)
                badge.visibility = View.VISIBLE
            } else {
                badge.visibility = View.GONE
            }

            val star = v.findViewById<TextView>(R.id.star)
            val fav = video.uri in favCache
            star.text = if (fav) "★" else "☆"
            star.setTextColor(
                ContextCompat.getColor(this@MainActivity, if (fav) R.color.accent else R.color.text)
            )
            star.setOnClickListener {
                Library.toggleFavorite(this@MainActivity, video.uri)
                refreshList()
            }

            val img = v.findViewById<ImageView>(R.id.thumb)
            img.tag = video.uri
            val bmp = Thumbs.get(this@MainActivity, video.uri) {
                // Nur dieses eine Bild setzen statt die ganze Liste neu aufzubauen
                val ready = Thumbs.peek(video.uri)
                if (ready != null && img.tag == video.uri) img.setImageBitmap(ready)
            }
            if (bmp != null) img.setImageBitmap(bmp) else img.setImageDrawable(null)
            return v
        }
    }
}
