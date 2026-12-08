package de.nico.autovideo

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

/**
 * Speichert die Videoliste, Favoriten, die letzte Abspielstelle, die Länge
 * und wann jedes Video zuletzt angesehen wurde.
 */
object Library {
    data class Video(val uri: String, val title: String)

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
            .putStringSet("favs", favs)
            .apply()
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
