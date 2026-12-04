package de.nico.autovideo.car

import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import de.nico.autovideo.Library
import de.nico.autovideo.PlayerHolder

/** Videoliste auf dem Auto-Display. */
class VideoListScreen(carContext: CarContext) : Screen(carContext) {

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
            list.addItem(
                Row.Builder()
                    .setTitle(video.title)
                    .setOnClickListener {
                        PlayerHolder.playIndex(carContext, index)
                        screenManager.pop()
                    }
                    .build()
            )
        }
        list.setNoItemsMessage("Noch keine Videos. Füge sie in der App auf dem Handy hinzu.")
        return ListTemplate.Builder()
            .setTitle("Videos")
            .setHeaderAction(Action.BACK)
            .setSingleList(list.build())
            .build()
    }
}
