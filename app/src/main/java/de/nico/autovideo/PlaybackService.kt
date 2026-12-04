package de.nico.autovideo

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.MediaItemsWithStartPosition
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Medien-App für Android Auto: Videoliste durchsuchen und abspielen.
 * Über diesen Weg läuft nur der Ton, deshalb funktioniert sie auch während der Fahrt.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val player = PlayerHolder.get(this)
        val openApp = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaLibrarySession.Builder(this, player, Callback())
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        PlayerHolder.savePosition()
        session?.player?.pause()
        session?.release()
        session = null
        super.onDestroy()
    }

    private inner class Callback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val meta = MediaMetadata.Builder()
                .setTitle("Videos")
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_VIDEOS)
                .build()
            val root = MediaItem.Builder().setMediaId(ROOT).setMediaMetadata(meta).build()
            return Futures.immediateFuture(LibraryResult.ofItem(root, params))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val items =
                if (parentId == ROOT) Library.mediaItems(this@PlaybackService) else emptyList()
            return Futures.immediateFuture(LibraryResult.ofItemList(items, params))
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val item = Library.find(this@PlaybackService, mediaId)
            return Futures.immediateFuture(
                if (item != null) LibraryResult.ofItem(item, null)
                else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            val resolved = mediaItems.map {
                Library.find(this@PlaybackService, it.mediaId) ?: it
            }.toMutableList()
            return Futures.immediateFuture(resolved)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val ctx = this@PlaybackService
            val all = Library.mediaItems(ctx)
            // Ein Video in Android Auto angetippt: ganze Liste laden, ab der letzten Stelle
            if (mediaItems.size == 1) {
                val idx = all.indexOfFirst { it.mediaId == mediaItems[0].mediaId }
                if (idx >= 0) {
                    return Futures.immediateFuture(
                        MediaItemsWithStartPosition(all, idx, Library.position(ctx, all[idx].mediaId))
                    )
                }
            }
            val resolved = mediaItems.map { Library.find(ctx, it.mediaId) ?: it }
            return Futures.immediateFuture(
                MediaItemsWithStartPosition(resolved, startIndex, startPositionMs)
            )
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo
        ): ListenableFuture<MediaItemsWithStartPosition> {
            val ctx = this@PlaybackService
            val all = Library.mediaItems(ctx)
            if (all.isEmpty()) {
                return Futures.immediateFuture(MediaItemsWithStartPosition(all, 0, 0L))
            }
            val last = Library.last(ctx)
            val idx = all.indexOfFirst { it.mediaId == last }.coerceAtLeast(0)
            return Futures.immediateFuture(
                MediaItemsWithStartPosition(all, idx, Library.position(ctx, all[idx].mediaId))
            )
        }
    }

    companion object {
        const val ROOT = "root"
    }
}
