package de.nico.autovideo

import android.Manifest
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.car.app.connection.CarConnection
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import com.google.common.util.concurrent.ListenableFuture

@OptIn(UnstableApi::class)
class MainActivity : ComponentActivity() {

    private lateinit var playerView: PlayerView
    private lateinit var overlay: TextView
    private lateinit var listView: ListView
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var projecting = false
    private var started = false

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

    // Ganzen Ordner (mit Unterordnern) nach Videos durchsuchen
    private val pickFolder =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
            if (tree == null) return@registerForActivityResult
            try {
                contentResolver.takePersistableUriPermission(
                    tree, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
            }
            Toast.makeText(this, "Suche Videos …", Toast.LENGTH_SHORT).show()
            val app = applicationContext
            Thread {
                val found = ArrayList<Pair<Uri, String>>()
                try {
                    DocumentFile.fromTreeUri(app, tree)?.let { collect(it, found, 0) }
                } catch (e: Exception) {
                }
                runOnUiThread {
                    val added = Library.addAll(app, found)
                    refreshList()
                    Toast.makeText(
                        this,
                        if (found.isEmpty()) "Keine Videos in diesem Ordner gefunden"
                        else "$added neue Videos hinzugefügt",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }.start()
        }

    private val askPermissions =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            MotionState.retryGps(this)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        playerView = findViewById(R.id.playerView)
        overlay = findViewById(R.id.overlay)
        listView = findViewById(R.id.list)

        findViewById<Button>(R.id.addButton).setOnClickListener {
            pickVideos.launch(arrayOf("video/*"))
        }
        findViewById<Button>(R.id.addFolderButton).setOnClickListener {
            pickFolder.launch(null)
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            PlayerHolder.playIndex(this, position)
        }
        listView.setOnItemLongClickListener { _, _, position, _ ->
            val video = Library.videos(this).getOrNull(position)
            if (video != null) {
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
            true
        }

        // Ist Android Auto verbunden, gehört das Bild dem Auto-Display (nur im Stand).
        CarConnection(this).type.observe(this) { type ->
            projecting = type == CarConnection.CONNECTION_TYPE_PROJECTION
            updatePlayerView()
        }

        requestNeededPermissions()
        refreshList()
    }

    override fun onStart() {
        super.onStart()
        started = true
        // Verbindet sich mit dem Wiedergabe-Dienst (Benachrichtigung, Lenkradtasten)
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        updatePlayerView()
    }

    override fun onStop() {
        started = false
        playerView.player = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private fun updatePlayerView() {
        if (!started) return
        if (projecting) {
            playerView.player = null
            overlay.visibility = View.VISIBLE
        } else {
            playerView.player = PlayerHolder.get(this)
            overlay.visibility = View.GONE
        }
    }

    private fun refreshList() {
        val titles = Library.videos(this).map { it.title }
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, titles)
    }

    private fun collect(dir: DocumentFile, out: MutableList<Pair<Uri, String>>, depth: Int) {
        if (depth > 6) return
        val files = dir.listFiles().sortedBy { it.name?.lowercase() ?: "" }
        for (f in files) {
            if (f.isDirectory) {
                collect(f, out, depth + 1)
            } else if (f.type?.startsWith("video/") == true) {
                val name = f.name ?: "Video"
                out.add(f.uri to if (name.contains('.')) name.substringBeforeLast('.') else name)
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
            Manifest.permission.ACCESS_COARSE_LOCATION,
            CAR_SPEED
        )
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = wanted.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) askPermissions.launch(missing.toTypedArray())
    }

    companion object {
        const val CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED"
    }
}
