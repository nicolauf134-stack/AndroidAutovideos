package de.nico.autovideo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.io.File

/**
 * Direkter Dateizugriff auf den Handyspeicher. Findet auch Videos, die die
 * Galerie nicht sieht: versteckte Dateien/Ordner (Name beginnt mit ".") und
 * Ordner mit einer .nomedia-Datei.
 */
object Storage {
    private val VIDEO_EXT = setOf(
        "mp4", "m4v", "mkv", "webm", "3gp", "3g2", "mov", "avi", "ts", "m2ts", "mts",
        "flv", "wmv", "mpg", "mpeg", "ogv", "vob"
    )

    fun root(): File = Environment.getExternalStorageDirectory()

    fun hasAccess(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(c, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** Erkennt auch getarnte Namen wie ".film.mp4" oder "film.mp4.bak". */
    fun isVideo(f: File): Boolean {
        val parts = f.name.lowercase().trimStart('.').split('.')
        if (parts.size < 2) return false
        return parts.drop(1).any { it in VIDEO_EXT }
    }

    fun title(f: File): String {
        val n = f.name.trimStart('.')
        val ext = n.substringAfterLast('.', "").lowercase()
        return if (ext in VIDEO_EXT) n.substringBeforeLast('.') else n
    }

    private fun skip(dir: File): Boolean {
        val base = root().absolutePath + "/Android/"
        val p = dir.absolutePath
        return p == base + "data" || p == base + "obb"
    }

    /** Sucht Videos in [dir] und allen Unterordnern, versteckte eingeschlossen. */
    fun scan(dir: File, out: MutableList<File>, depth: Int = 0) {
        if (depth > 15) return
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return
        for (f in files.sortedBy { it.name.lowercase() }) {
            if (f.isDirectory) {
                if (!skip(f)) scan(f, out, depth + 1)
            } else if (isVideo(f) && f.length() > 0) {
                out.add(f)
            }
        }
    }

    fun subfolders(dir: File): List<File> =
        (try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: emptyArray()).filter { it.isDirectory && !skip(it) }.sortedBy { it.name.lowercase() }

    fun videoCount(dir: File): Int =
        (try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: emptyArray()).count { it.isFile && isVideo(it) }
}
