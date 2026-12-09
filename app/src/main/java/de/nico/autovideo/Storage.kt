package de.nico.autovideo

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.io.File
import java.io.RandomAccessFile

/**
 * Direkter Dateizugriff auf den Handyspeicher. Findet auch Videos, die die
 * Galerie nicht sieht: versteckte Dateien/Ordner (Name beginnt mit "."),
 * Ordner mit einer .nomedia-Datei und Dateien ganz ohne Endung.
 */
object Storage {
    private val VIDEO_EXT = setOf(
        "mp4", "m4v", "mkv", "webm", "3gp", "3g2", "mov", "avi", "ts", "m2ts", "mts",
        "flv", "wmv", "mpg", "mpeg", "ogv", "vob"
    )

    // Bekannte Nicht-Video-Endungen: diese Dateien werden nicht geöffnet (spart Zeit)
    private val OTHER_EXT = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng", "raw",
        "mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr",
        "txt", "json", "xml", "log", "db", "sqlite", "html", "css", "js",
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "zip", "rar", "7z",
        "apk", "obb", "so", "dex", "jar", "bin", "dat", "nomedia", "ttf", "otf"
    )

    private const val MIN_SNIFF_SIZE = 50_000L

    fun root(): File = Environment.getExternalStorageDirectory()

    fun hasAccess(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(c, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun extensions(f: File): List<String> =
        f.name.lowercase().trimStart('.').split('.').drop(1)

    /** Erkennt Videos an der Endung (auch getarnt wie "film.mp4.bak") oder am Dateiinhalt. */
    fun isVideo(f: File): Boolean {
        val exts = extensions(f)
        if (exts.any { it in VIDEO_EXT }) return true
        val last = exts.lastOrNull()
        if (last != null && last in OTHER_EXT) return false
        return f.length() >= MIN_SNIFF_SIZE && looksLikeVideo(f)
    }

    /** Prüft die ersten Bytes auf bekannte Video-Formate. */
    fun looksLikeVideo(f: File): Boolean {
        val h = ByteArray(16)
        val n = try {
            RandomAccessFile(f, "r").use { it.read(h) }
        } catch (e: Exception) {
            -1
        }
        if (n < 12) return false
        fun at(i: Int, s: String) = s.indices.all { h[i + it] == s[it].code.toByte() }
        return at(4, "ftyp") ||                         // MP4, MOV, 3GP, M4V
            (h[0] == 0x1A.toByte() && h[1] == 0x45.toByte() &&
                h[2] == 0xDF.toByte() && h[3] == 0xA3.toByte()) || // MKV, WebM
            (at(0, "RIFF") && at(8, "AVI ")) ||         // AVI
            at(0, "FLV") ||                             // FLV
            (at(4, "moov") || at(4, "mdat") || at(4, "free") || at(4, "wide")) // ältere MOV
    }

    fun title(f: File): String {
        val n = f.name.trimStart('.')
        val ext = n.substringAfterLast('.', "").lowercase()
        return if (ext in VIDEO_EXT) n.substringBeforeLast('.') else n
    }

    private fun skip(dir: File): Boolean {
        val base = root().absolutePath + "/Android/"
        val p = dir.absolutePath
        // AutoVideo/ ist der eigene Sicherungsordner: nicht doppelt einlesen
        return p == base + "data" || p == base + "obb" || p == root().absolutePath + "/AutoVideo"
    }

    /** Ergebnis einer Suche: gefundene Videos und unlesbare Dateien ohne Endung. */
    class ScanResult {
        val videos = ArrayList<File>()
        var unreadable = 0
    }

    /** Sucht Videos in [dir] und allen Unterordnern, versteckte eingeschlossen. */
    fun scan(dir: File, result: ScanResult, depth: Int = 0) {
        if (depth > 15) return
        val files = try {
            dir.listFiles()
        } catch (e: Exception) {
            null
        } ?: return
        for (f in files.sortedBy { it.name.lowercase() }) {
            if (f.isDirectory) {
                if (!skip(f)) scan(f, result, depth + 1)
            } else if (f.length() > 0) {
                if (isVideo(f)) {
                    result.videos.add(f)
                } else if (extensions(f).isEmpty() && f.length() >= MIN_SNIFF_SIZE) {
                    // Große Datei ohne Endung, die kein bekanntes Video ist:
                    // wahrscheinlich verschlüsselt (z. B. Privat-Safe des Handys)
                    result.unreadable++
                }
            }
        }
    }

    fun scan(dir: File, out: MutableList<File>) {
        val r = ScanResult()
        scan(dir, r)
        out.addAll(r.videos)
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
