package de.nico.autovideo

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * Speichert die Videoliste, Favoriten, Markierungen, Playlists, die letzte
 * Abspielstelle, die Länge und wann jedes Video zuletzt angesehen wurde.
 */
object Library {
    data class Video(val uri: String, val title: String)
    data class Mark(val pos: Long, val label: String)
    data class Folder(val path: String, val name: String, val videos: List<Video>)

    /** Sortiert wie ein Mensch: "Folge 2" vor "Folge 10". */
    val NATURAL: Comparator<String> = Comparator<String> { a, b ->
        val re = Regex("\\d+|\\D+")
        val ra = re.findAll(a.lowercase()).map { it.value }.toList()
        val rb = re.findAll(b.lowercase()).map { it.value }.toList()
        var i = 0
        while (i < ra.size && i < rb.size) {
            val x = ra[i]
            val y = rb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                val nx = x.trimStart('0')
                val ny = y.trimStart('0')
                if (nx.length != ny.length) nx.length - ny.length else nx.compareTo(ny)
            } else {
                x.compareTo(y)
            }
            if (c != 0) return@Comparator c
            i++
        }
        ra.size - rb.size
    }

    private fun prefs(c: Context) =
        c.applicationContext.getSharedPreferences("library", Context.MODE_PRIVATE)

    fun videos(c: Context): List<Video> {
        val arr = try {
            JSONArray(prefs(c).getString("videos", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val out = ArrayList<Video>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Video(o.optString("uri"), o.optString("title", "Video")))
        }
        return out
    }

    private fun store(c: Context, list: List<Video>) {
        val arr = JSONArray()
        for (v in list) arr.put(JSONObject().put("uri", v.uri).put("title", v.title))
        prefs(c).edit().putString("videos", arr.toString()).apply()
    }

    fun add(c: Context, uri: Uri, title: String) {
        addAll(c, listOf(uri to title))
    }

    /** Fügt mehrere Videos hinzu und gibt zurück, wie viele neu waren. */
    fun addAll(c: Context, items: List<Pair<Uri, String>>): Int {
        val list = videos(c).toMutableList()
        val known = list.map { it.uri }.toHashSet()
        var added = 0
        for ((uri, title) in items) {
            val key = uri.toString()
            if (!known.add(key)) continue
            list.add(Video(key, title))
            added++
        }
        if (added > 0) store(c, list)
        return added
    }

    fun remove(c: Context, uri: String) {
        store(c, videos(c).filter { it.uri != uri })
        val favs = HashSet(favSet(c))
        favs.remove(uri)
        prefs(c).edit()
            .remove("pos_$uri")
            .remove("dur_$uri")
            .remove("played_$uri")
            .remove("marks_$uri")
            .putStringSet("favs", favs)
            .apply()
        for (name in playlistNames(c)) removeFromPlaylist(c, name, uri)
    }

    fun rename(c: Context, uri: String, title: String) {
        store(c, videos(c).map { if (it.uri == uri) Video(uri, title) else it })
    }

    // ---------- Favoriten ----------

    private fun favSet(c: Context): Set<String> =
        prefs(c).getStringSet("favs", null) ?: emptySet()

    fun isFavorite(c: Context, uri: String): Boolean = uri in favSet(c)

    /** Schaltet den Favoriten um und gibt den neuen Zustand zurück. */
    fun toggleFavorite(c: Context, uri: String): Boolean {
        val s = HashSet(favSet(c))
        val now = if (s.contains(uri)) {
            s.remove(uri)
            false
        } else {
            s.add(uri)
            true
        }
        prefs(c).edit().putStringSet("favs", s).apply()
        return now
    }

    fun favorites(c: Context): List<Video> {
        val s = favSet(c)
        return videos(c).filter { it.uri in s }
    }

    // ---------- Markierungen (Stellen im Video) ----------

    fun marks(c: Context, uri: String): List<Mark> {
        val arr = try {
            JSONArray(prefs(c).getString("marks_$uri", "[]"))
        } catch (e: Exception) {
            JSONArray()
        }
        val out = ArrayList<Mark>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out.add(Mark(o.optLong("pos"), o.optString("label", "")))
        }
        return out.sortedBy { it.pos }
    }

    private fun storeMarks(c: Context, uri: String, list: List<Mark>) {
        if (list.isEmpty()) {
            prefs(c).edit().remove("marks_$uri").apply()
            return
        }
        val arr = JSONArray()
        for (m in list.sortedBy { it.pos }) arr.put(JSONObject().put("pos", m.pos).put("label", m.label))
        prefs(c).edit().putString("marks_$uri", arr.toString()).apply()
    }

    /** Setzt eine Markierung. Eine Markierung im Abstand unter 1,5 s wird ersetzt. */
    fun addMark(c: Context, uri: String, pos: Long, label: String) {
        val list = marks(c, uri).filter { abs(it.pos - pos) > 1_500 }.toMutableList()
        list.add(Mark(pos, label))
        storeMarks(c, uri, list)
    }

    fun removeMarks(c: Context, uri: String, positions: Collection<Long>) {
        storeMarks(c, uri, marks(c, uri).filter { it.pos !in positions })
    }

    fun markedVideos(c: Context): List<Video> {
        val p = prefs(c)
        return videos(c).filter { p.contains("marks_${it.uri}") }
    }

    // ---------- Playlists ----------

    private fun playlistsJson(c: Context): JSONObject = try {
        JSONObject(prefs(c).getString("playlists", "{}") ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    private fun saveJson(c: Context, o: JSONObject) {
        prefs(c).edit().putString("playlists", o.toString()).apply()
    }

    fun playlistNames(c: Context): List<String> {
        val out = ArrayList<String>()
        val it = playlistsJson(c).keys()
        while (it.hasNext()) out.add(it.next())
        return out.sortedWith(NATURAL)
    }

    fun playlistUris(c: Context, name: String): List<String> {
        val arr = playlistsJson(c).optJSONArray(name) ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until arr.length()) out.add(arr.optString(i))
        return out
    }

    fun playlist(c: Context, name: String): List<Video> {
        val all = videos(c).associateBy { it.uri }
        return playlistUris(c, name).mapNotNull { all[it] }
    }

    private fun storePlaylist(c: Context, name: String, uris: List<String>) {
        val o = playlistsJson(c)
        o.put(name, JSONArray(uris))
        saveJson(c, o)
    }

    fun createPlaylist(c: Context, name: String) {
        if (!playlistsJson(c).has(name)) storePlaylist(c, name, emptyList())
    }

    fun addToPlaylist(c: Context, name: String, uris: List<String>): Int {
        val cur = playlistUris(c, name)
        val add = uris.filter { it !in cur }.distinct()
        storePlaylist(c, name, cur + add)
        return add.size
    }

    fun removeFromPlaylist(c: Context, name: String, uri: String) {
        val cur = playlistUris(c, name)
        if (uri in cur) storePlaylist(c, name, cur.filter { it != uri })
    }

    fun deletePlaylist(c: Context, name: String) {
        val o = playlistsJson(c)
        o.remove(name)
        saveJson(c, o)
    }

    fun renamePlaylist(c: Context, old: String, new: String) {
        if (old == new) return
        val uris = playlistUris(c, old)
        deletePlaylist(c, old)
        storePlaylist(c, new, uris)
    }

    /** Sortiert eine Playlist nach Titel, z. B. Folge 1, 2, 10. */
    fun sortPlaylist(c: Context, name: String) {
        val sorted = playlist(c, name).sortedWith(compareBy<Video, String>(NATURAL) { it.title })
        storePlaylist(c, name, sorted.map { it.uri })
    }

    // ---------- Ordner (automatisch) ----------

    fun folders(c: Context): List<Folder> {
        val groups = LinkedHashMap<String, MutableList<Video>>()
        for (v in videos(c)) {
            val u = Uri.parse(v.uri)
            val key = if (u.scheme == "file") File(u.path ?: "").parent ?: "/" else "auswahl"
            groups.getOrPut(key) { ArrayList() }.add(v)
        }
        return groups.entries.map { (path, list) ->
            val name = if (path == "auswahl") "Einzeln ausgewählt" else File(path).name.ifEmpty { path }
            Folder(path, name, list.sortedWith(compareBy<Video, String>(NATURAL) { it.title }))
        }.sortedWith(compareBy<Folder, String>(NATURAL) { it.name })
    }

    // ---------- Zuletzt gesehen ----------

    fun markPlayed(c: Context, uri: String) {
        prefs(c).edit().putLong("played_$uri", System.currentTimeMillis()).apply()
    }

    fun lastPlayed(c: Context, uri: String): Long = prefs(c).getLong("played_$uri", 0L)

    fun recent(c: Context): List<Video> {
        val p = prefs(c)
        return videos(c)
            .map { it to p.getLong("played_${it.uri}", 0L) }
            .filter { it.second > 0L }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    // ---------- Länge und Abspielstelle ----------

    fun duration(c: Context, uri: String): Long = prefs(c).getLong("dur_$uri", 0L)

    fun saveDuration(c: Context, uri: String, ms: Long) {
        if (ms > 0) prefs(c).edit().putLong("dur_$uri", ms).apply()
    }

    fun position(c: Context, id: String): Long = prefs(c).getLong("pos_$id", 0L)

    fun savePosition(c: Context, id: String, pos: Long) {
        prefs(c).edit().putLong("pos_$id", pos).apply()
    }

    fun last(c: Context): String? = prefs(c).getString("last", null)

    fun setLast(c: Context, id: String) {
        prefs(c).edit().putString("last", id).apply()
    }

    fun toMediaItem(v: Video): MediaItem {
        val meta = MediaMetadata.Builder()
            .setTitle(v.title)
            .setDisplayTitle(v.title)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO)
            .build()
        return MediaItem.Builder()
            .setMediaId(v.uri)
            .setUri(Uri.parse(v.uri))
            .setMediaMetadata(meta)
            .build()
    }

    fun mediaItems(c: Context): List<MediaItem> = videos(c).map { toMediaItem(it) }

    fun find(c: Context, id: String): MediaItem? =
        videos(c).firstOrNull { it.uri == id }?.let { toMediaItem(it) }
}
