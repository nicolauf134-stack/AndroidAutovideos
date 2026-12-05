package de.nico.autovideo.car

import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import de.nico.autovideo.Library
import de.nico.autovideo.PlayerHolder
import de.nico.autovideo.Thumbs

/** Videoliste auf dem Auto-Display, mit Vorschaubild und letzter Stelle. */
class VideoListScreen(carContext: CarContext) : Screen(carContext) {

    private val handler = Handler(Looper.getMainLooper())
    private var refreshQueued = false

    // Neue Vorschaubilder gesammelt nachladen, statt bei jedem Bild neu zu zeichnen
    private val onThumb: () -> Unit = {
        if (!refreshQueued) {
            refreshQueued = true
            handler.postDelayed({
                refreshQueued = false
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) invalidate()
            }, 500)
        }
    }

    @Suppress("DEPRECATION")
    override fun onGetTemplate(): Template {
        val videos = Library.videos(carContext)
        val limit = try {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        } catch (e: Exception) {
            6
        }
        val list = ItemList.Builder()
        videos.take(limit).forEachIndexed { index, video ->
            val row = Row.Builder()
                .setTitle(video.title)
                .setOnClickListener {
                    PlayerHolder.playIndex(carContext, index)
                    screenManager.pop()
                }
            val pos = Library.position(carContext, video.uri)
            if (pos > 0) row.addText("Weiter bei " + format(pos))
            val thumb = Thumbs.get(carContext, video.uri, onThumb)
            if (thumb != null) {
                row.setImage(
                    CarIcon.Builder(IconCompat.createWithBitmap(thumb)).build(),
                    Row.IMAGE_TYPE_LARGE
                )
            }
            list.addItem(row.build())
        }
        list.setNoItemsMessage("Noch keine Videos. Füge sie in der App auf dem Handy hinzu.")
        return ListTemplate.Builder()
            .setTitle("Videos")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }

    private fun format(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }
}
