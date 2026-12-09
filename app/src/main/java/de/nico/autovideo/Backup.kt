package de.nico.autovideo

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Sicherung, die eine Deinstallation überlebt.
 *
 * - /AutoVideo/backup.json im Handyspeicher: alle Einstellungen, Videoliste, Favoriten,
 *   Markierungen, Playlists, Abspielstellen, Klang, Cockpit (alle SharedPreferences).
 * - /AutoVideo/Favoriten/: Favoriten-Videos als zweite Kopie.
 * Der Ordner hat eine .nomedia-Datei, die Galerie zeigt ihn also nicht.
 * Bei einer Neuinstallation (leere App) wird die Sicherung automatisch zurückgespielt,
 * sobald "Zugriff auf alle Dateien" erlaubt ist.
 */
object Backup {
    private val NAMES = listOf("library", "settings", "carmon", "obd", "audiofx")
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private val copier = Executors.newSingleThreadExecutor()
    private val listeners = ArrayList<SharedPreferences.OnSharedPreferenceChangeListener>()

    @Volatile private var started = false
    @Volatile private var ready = false
    private var oldKept = false

    /** Wird (im Hauptthread) aufgerufen, wenn eine Sicherung zurückgespielt wurde. */
    @Volatile var onRestored: (() -> Unit)? = null

    fun dir() = File(Storage.root(), "AutoVideo")
    fun file() = File(dir(), "backup.json")
    fun favDir() = File(dir(), "Favoriten")

    fun lastSaved(): Long = file().takeIf { it.exists() }?.lastModified() ?: 0L

    private fun toast(app: Context, msg: String) {
        main.post { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
    }

    /** Beim App-Start (und beim Zurückkommen) aufrufen. */
    @Synchronized
    fun start(c: Context) {
        val app = c.applicationContext
        if (!started) {
            started = true
            for (n in NAMES) {
                val p = app.getSharedPreferences(n, Context.MODE_PRIVATE)
                val l = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                    scheduleSave(app)
                    if (n == "library" && key == "favs") favsChanged(app, sp)
                }
                listeners.add(l) // stark halten, sonst räumt Android den Listener weg
                p.registerOnSharedPreferenceChangeListener(l)
            }
        }
        check(app)
    }

    @Volatile private var lastFavs: Set<String> = emptySet()

    private fun currentFavs(app: Context): Set<String> =
        HashSet(app.getSharedPreferences("library", Context.MODE_PRIVATE).getStringSet("favs", null) ?: emptySet())

    /** Favoriten wurden geändert: neue kopieren, entfernte (wenn das Original noch da ist) wieder löschen. */
    private fun favsChanged(app: Context, sp: SharedPreferences) {
        if (!ready) return
        val now: Set<String> = HashSet(sp.getStringSet("favs", null) ?: emptySet())
        val prev = lastFavs
        lastFavs = now
        for (u in now - prev) onFavoriteChanged(app, u, true)
        for (u in prev - now) onFavoriteChanged(app, u, false)
    }

    private fun isFresh(app: Context): Boolean {
        val p = app.getSharedPreferences("library", Context.MODE_PRIVATE)
        val favs = p.getStringSet("favs", null)
        return Library.videos(app).isEmpty() && (favs == null || favs.isEmpty())
    }

    private fun check(app: Context) {
        if (ready || !Storage.hasAccess(app)) return
        io.execute {
            try {
                if (ready) return@execute
                val f = file()
                var restored = false
                if (f.exists() && isFresh(app)) {
                    restore(app, f)
                    restored = true
                }
                repairMissing(app)
                lastFavs = currentFavs(app)
                ready = true
                if (restored) {
                    main.post { onRestored?.invoke() }
                }
                save(app)
                syncFavCopies(app)
            } catch (e: Exception) {
                // Nicht bereit: es wird nichts überschrieben, beim nächsten Start neuer Versuch
            }
        }
    }

    // ---------- Speichern ----------

    private fun scheduleSave(app: Context) {
        if (!ready) return
        main.removeCallbacks(saveRunnable)
        saver = app
        main.postDelayed(saveRunnable, 10_000)
    }

    private var saver: Context? = null
    private val saveRunnable = Runnable { saver?.let { saveAsync(it) } }

    fun saveAsync(c: Context) {
        val app = c.applicationContext
        io.execute { try { save(app) } catch (e: Exception) { } }
    }

    @Synchronized
    private fun save(app: Context) {
        if (!ready || !Storage.hasAccess(app)) return
        val d = dir()
        d.mkdirs()
        val nm = File(d, ".nomedia")
        if (!nm.exists()) nm.createNewFile()
        val all = JSONObject()
        for (n in NAMES) {
            val o = JSONObject()
            for ((k, v) in app.getSharedPreferences(n, Context.MODE_PRIVATE).all) {
                val e = JSONObject()
                when (v) {
                    is String -> e.put("t", "s").put("v", v)
                    is Int -> e.put("t", "i").put("v", v)
                    is Long -> e.put("t", "l").put("v", v)
                    is Float -> e.put("t", "f").put("v", v.toDouble())
                    is Boolean -> e.put("t", "b").put("v", v)
                    is Set<*> -> e.put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                    else -> continue
                }
                o.put(k, e)
            }
            all.put(n, o)
        }
        val root = JSONObject().put("app", "AutoVideo").put("saved", System.currentTimeMillis()).put("prefs", all)
        val f = file()
        // Einmal pro Start die vorherige Sicherung als Notfallkopie aufheben
        if (!oldKept && f.exists() && f.length() > 0) {
            f.copyTo(File(d, "backup.old.json"), overwrite = true)
            oldKept = true
        }
        val tmp = File(d, "backup.tmp")
        tmp.writeText(root.toString())
        if (!tmp.renameTo(f)) {
            f.writeText(tmp.readText())
            tmp.delete()
        }
    }

    // ---------- Zurückspielen ----------

    private fun restore(app: Context, f: File) {
        val prefsObj = JSONObject(f.readText()).optJSONObject("prefs") ?: return
        for (n in NAMES) {
            val o = prefsObj.optJSONObject(n) ?: continue
            val ed = app.getSharedPreferences(n, Context.MODE_PRIVATE).edit()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val e = o.optJSONObject(k) ?: continue
                when (e.optString("t")) {
                    "s" -> ed.putString(k, e.getString("v"))
                    "i" -> ed.putInt(k, e.getInt("v"))
                    "l" -> ed.putLong(k, e.getLong("v"))
                    "f" -> ed.putFloat(k, e.getDouble("v").toFloat())
                    "b" -> ed.putBoolean(k, e.getBoolean("v"))
                    "set" -> {
                        val a = e.getJSONArray("v")
                        val s = HashSet<String>()
                        for (i in 0 until a.length()) s.add(a.getString(i))
                        ed.putStringSet(k, s)
                    }
                }
            }
            ed.commit()
        }
    }

    /** Von Hand: Sicherung jetzt zurückspielen (überschreibt die aktuellen Daten). */
    fun restoreNow(c: Context): Boolean {
        val app = c.applicationContext
        val f = file()
        if (!f.exists() || !Storage.hasAccess(app)) return false
        return try {
            restore(app, f)
            repairMissing(app)
            true
        } catch (e: Exception) {
            false
        }
    }

    // ---------- Favoriten-Kopien ----------

    fun copyOf(uri: String): File? {
        val u = Uri.parse(uri)
        if (u.scheme != "file") return null
        val f = File(u.path ?: return null)
        if (f.absolutePath.startsWith(dir().absolutePath)) return null
        return File(favDir(), Integer.toHexString(f.absolutePath.hashCode()) + "_" + f.name.trimStart('.'))
    }

    /** Nach dem Umschalten eines Favoriten: Kopie anlegen bzw. entfernen. */
    fun onFavoriteChanged(c: Context, uri: String, nowFav: Boolean) {
        val app = c.applicationContext
        if (!Storage.hasAccess(app)) return
        copier.execute {
            try {
                if (nowFav) {
                    if (copy(app, uri)) toast(app, "★ Zweite, unsichtbare Kopie liegt in AutoVideo/Favoriten")
                } else {
                    val dst = copyOf(uri) ?: return@execute
                    val src = File(Uri.parse(uri).path ?: return@execute)
                    // Kopie nur löschen, wenn das Original noch da ist
                    if (src.exists() && dst.exists()) dst.delete()
                }
            } catch (e: Exception) {
            }
        }
    }

    private fun copy(app: Context, uri: String): Boolean {
        val dst = copyOf(uri) ?: return false
        val src = File(Uri.parse(uri).path ?: return false)
        if (!src.exists() || !src.isFile) return false
        if (dst.exists() && dst.length() == src.length()) return false
        val dir = favDir()
        dir.mkdirs()
        val nm = File(dir, ".nomedia")
        if (!nm.exists()) nm.createNewFile()
        if (dir.usableSpace < src.length() + 300L * 1024 * 1024) {
            toast(app, "Zu wenig Speicher für die Favoriten-Kopie von ${src.name}")
            return false
        }
        val part = File(dir, dst.name + ".part")
        try {
            src.inputStream().use { i -> part.outputStream().use { o -> i.copyTo(o, 1 shl 20) } }
            if (dst.exists()) dst.delete()
            part.renameTo(dst)
        } catch (e: Exception) {
            part.delete()
            toast(app, "Kopie fehlgeschlagen: ${src.name}")
            return false
        }
        return true
    }

    /** Legt für alle Favoriten ohne Kopie eine an (läuft im Hintergrund). */
    private fun syncFavCopies(app: Context) {
        val favs = Library.favorites(app).map { it.uri }
        copier.execute {
            var n = 0
            for (u in favs) {
                try {
                    if (copy(app, u)) n++
                } catch (e: Exception) {
                }
            }
            if (n > 0) toast(app, "$n Favoriten zusätzlich gesichert (AutoVideo/Favoriten)")
        }
    }

    /** Fehlt das Original eines Favoriten, aber die Kopie ist da, zeigt die App auf die Kopie. */
    private fun repairMissing(app: Context) {
        for (v in Library.favorites(app)) {
            val u = Uri.parse(v.uri)
            if (u.scheme != "file") continue
            val orig = File(u.path ?: continue)
            if (orig.exists()) continue
            val cp = copyOf(v.uri) ?: continue
            if (cp.exists()) migrateUri(app, v.uri, Uri.fromFile(cp).toString())
        }
    }

    private fun migrateUri(app: Context, old: String, new: String) {
        val oldEsc = old.replace("/", "\\/")
        val newEsc = new.replace("/", "\\/")
        fun fixV(s: String): String = if (s == old) new else
            s.replace("\"$old\"", "\"$new\"").replace("\"$oldEsc\"", "\"$newEsc\"")
        for (n in NAMES) {
            val p = app.getSharedPreferences(n, Context.MODE_PRIVATE)
            val ed = p.edit()
            var changed = false
            for ((k, v) in p.all) {
                val nk = if (k.endsWith("_$old")) k.removeSuffix(old) + new else k
                val nv: Any? = when (v) {
                    is String -> fixV(v)
                    is Set<*> -> v.map { fixV(it.toString()) }.toHashSet()
                    else -> v
                }
                if (nk == k && nv == v) continue
                changed = true
                if (nk != k) ed.remove(k)
                when (nv) {
                    is String -> ed.putString(nk, nv)
                    is Int -> ed.putInt(nk, nv)
                    is Long -> ed.putLong(nk, nv)
                    is Float -> ed.putFloat(nk, nv)
                    is Boolean -> ed.putBoolean(nk, nv)
                    is Set<*> -> ed.putStringSet(nk, nv.map { it.toString() }.toHashSet())
                }
            }
            if (changed) ed.commit()
        }
    }
}
