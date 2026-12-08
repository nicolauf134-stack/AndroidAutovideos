package de.nico.autovideo

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer

/**
 * Ein einziger Player für Handy und Auto-Display.
 * Dadurch läuft der Ton nahtlos weiter, egal ob gerade ein Bild angezeigt wird.
 */
@OptIn(UnstableApi::class)
object PlayerHolder {
    private var player: ExoPlayer? = null
    private var appContext: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private var currentId: String? = null

    private val saver = object : Runnable {
        override fun run() {
            savePosition()
            handler.postDelayed(this, 5_000)
        }
    }

    fun get(context: Context): ExoPlayer {
        player?.let { return it }
        val app = context.applicationContext
        appContext = app
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        // Decoder-Fallback: Klappt der erste Decoder nicht, wird ein anderer probiert
        val renderers = DefaultRenderersFactory(app).setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(app, renderers)
            .setAudioAttributes(attrs, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(30_000)
            .setSeekForwardIncrementMs(30_000)
            .build()
        // Feste Audio-Sitzung, an die die Klang-Effekte gehängt werden
        try {
            val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val sid = am.generateAudioSessionId()
            if (sid != AudioManager.ERROR) {
                p.setAudioSessionId(sid)
                AudioFx.init(app, sid)
            }
        } catch (e: Exception) {}
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                savePosition()
                handler.removeCallbacks(saver)
                if (isPlaying) handler.postDelayed(saver, 5_000)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val previous = currentId
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && previous != null) {
                    Library.savePosition(app, previous, 0L)
                }
                currentId = mediaItem?.mediaId
                currentId?.let {
                    Library.setLast(app, it)
                    Library.markPlayed(app, it)
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val d = p.duration
                    if (d != C.TIME_UNSET && d > 0) currentId?.let { Library.saveDuration(app, it, d) }
                }
                if (playbackState == Player.STATE_ENDED) {
                    currentId?.let { Library.savePosition(app, it, 0L) }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val title = p.currentMediaItem?.mediaMetadata?.title ?: "Video"
                val hasNext = p.hasNextMediaItem()
                Toast.makeText(
                    app,
                    "„$title“ kann nicht abgespielt werden (${error.errorCodeName})." +
                        if (hasNext) " Weiter mit dem nächsten Video." else "",
                    Toast.LENGTH_LONG
                ).show()
                if (hasNext) {
                    p.seekToNextMediaItem()
                    p.prepare()
                    p.play()
                }
            }
        })
        player = p
        return p
    }

    fun savePosition() {
        val p = player ?: return
        val app = appContext ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        if (p.playbackState == Player.STATE_ENDED) return
        var pos = p.currentPosition
        val dur = p.duration
        if (dur != C.TIME_UNSET && dur > 0) {
            Library.saveDuration(app, id, dur)
            if (pos > dur - 5_000) pos = 0L
        }
        Library.savePosition(app, id, pos)
    }

    /** Spielt die ganze Liste ab Video [index], an der zuletzt gehörten Stelle. */
    fun playIndex(context: Context, index: Int) {
        playList(context, Library.videos(context), index)
    }

    /** Spielt eine beliebige Auswahl (z. B. Favoriten) ab Video [index]. */
    fun playList(context: Context, list: List<Library.Video>, index: Int) {
        if (index !in list.indices) return
        val p = get(context)
        savePosition()
        val items = list.map { Library.toMediaItem(it) }
        val start = Library.position(context, items[index].mediaId)
        p.setMediaItems(items, index, start)
        p.prepare()
        p.play()
    }

    fun resumeLast(context: Context) {
        val items = Library.videos(context)
        if (items.isEmpty()) return
        val last = Library.last(context)
        val idx = items.indexOfFirst { it.uri == last }.coerceAtLeast(0)
        playList(context, items, idx)
    }

    fun togglePlay(context: Context) {
        val p = get(context)
        if (p.isPlaying) {
            p.pause()
            return
        }
        if (p.mediaItemCount == 0) {
            resumeLast(context)
            return
        }
        if (p.playbackState == Player.STATE_IDLE) p.prepare()
        p.play()
    }
}
