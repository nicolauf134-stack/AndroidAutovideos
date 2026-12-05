package de.nico.autovideo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Vorschaubilder für Videos. Werden im Hintergrund erzeugt und auf dem Handy
 * zwischengespeichert, damit die Liste im Auto schnell bleibt.
 */
object Thumbs {
    private const val SIZE = 320

    private val cache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val failed = HashSet<String>()
    private val pending = HashSet<String>()
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Nur aus dem Zwischenspeicher, ohne zu laden. */
    fun peek(uri: String): Bitmap? = cache.get(uri)

    /** Liefert das Bild sofort, falls vorhanden. Sonst wird es geladen und [onReady] gerufen. */
    fun get(context: Context, uri: String, onReady: () -> Unit): Bitmap? {
        cache.get(uri)?.let { return it }
        if (uri in failed || uri in pending) return null
        pending.add(uri)
        val app = context.applicationContext
        executor.execute {
            val bmp = load(app, uri)
            main.post {
                pending.remove(uri)
                if (bmp != null) {
                    cache.put(uri, bmp)
                    onReady()
                } else {
                    failed.add(uri)
                }
            }
        }
        return null
    }

    private fun fileFor(c: Context, uri: String): File {
        val md = MessageDigest.getInstance("MD5").digest(uri.toByteArray())
        val name = md.joinToString("") { "%02x".format(it) }
        return File(File(c.cacheDir, "thumbs"), "$name.jpg")
    }

    private fun load(c: Context, uri: String): Bitmap? {
        val file = fileFor(c, uri)
        if (file.exists()) {
            BitmapFactory.decodeFile(file.path)?.let { return it }
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(c, Uri.parse(uri))
            val frame = r.getFrameAtTime(3_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: r.frameAtTime
                ?: return null
            val scale = SIZE.toFloat() / maxOf(frame.width, frame.height)
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    frame,
                    (frame.width * scale).toInt().coerceAtLeast(1),
                    (frame.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else frame
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            small
        } catch (e: Exception) {
            null
        } finally {
            try {
                r.release()
            } catch (e: Exception) {
            }
        }
    }
}
