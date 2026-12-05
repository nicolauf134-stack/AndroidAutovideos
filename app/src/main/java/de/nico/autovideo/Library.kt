package de.nico.autovideo

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

/** Speichert die Videoliste und die letzte Abspielstelle jedes Videos. */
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
        setFavorite(c, uri, false)
        prefs(c).edit().remove("pos_$uri").remove("played_$uri").apply()
    }

    // ---------- Favoriten ----------

    fun favorites(c: Context): Set<String> =
        prefs(c).getStringSet("favs", null)?.toSet() ?: emptySet()

    fun isFavorite(c: Context, id: String): Boolean = id in favorites(c)

    fun setFavorite(c: Context, id: String, fav: Boolean) {
        val set = favorites(c).toMutableSet()
        if (fav) set.add(id) else set.remove(id)
        prefs(c).edit().putStringSet("favs", set).apply()
    }

    /** Schaltet Favorit um und gibt den neuen Zustand zurück. */
    fun toggleFavorite(c: Context, id: String): Boolean {
        val now = !isFavorite(c, id)
        setFavorite(c, id, now)
        return now
    }

    // ---------- Zuletzt gesehen ----------

    fun lastPlayed(c: Context, id: String): Long = prefs(c).getLong("played_$id", 0L)

    fun position(c: Context, id: String): Long = prefs(c).getLong("pos_$id", 0L)

    fun savePosition(c: Context, id: String, pos: Long) {
        prefs(c).edit().putLong("pos_$id", pos).apply()
    }

    fun last(c: Context): String? = prefs(c).getString("last", null)

    fun setLast(c: Context, id: String) {
        prefs(c).edit()
            .putString("last", id)
            .putLong("played_$id", System.currentTimeMillis())
            .apply()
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
