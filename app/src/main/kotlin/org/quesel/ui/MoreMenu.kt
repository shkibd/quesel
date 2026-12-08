package org.quesel.ui

import android.app.Activity
import android.view.View
import android.widget.PopupMenu
import org.quesel.capture.EdgeModes
import org.quesel.capture.EdgeService

/**
 * The "More" popup of the overlay's top row: actions on the whole screen that do not belong to a
 * selection. A long screenshot and live translation need the accessibility service, so they are
 * only offered while it is running.
 */
object MoreMenu {
    fun show(
        activity: Activity,
        anchor: View,
        hasService: Boolean,
        longScreenshot: () -> Unit,
        liveTranslate: () -> Unit,
        save: () -> Unit,
        share: () -> Unit,
        history: () -> Unit,
    ) {
        val popup = PopupMenu(activity, anchor)
        val menu = popup.menu
        if (hasService) {
            menu.add(0, 1, 0, "Long screenshot")
            menu.add(0, 2, 1, "Live translate")
        }
        menu.add(0, 3, 2, "Save")
        menu.add(0, 4, 3, "Share")
        menu.add(0, 5, 4, "History")
        popup.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> longScreenshot()
                2 -> liveTranslate()
                3 -> save()
                4 -> share()
                5 -> history()
            }
            true
        }
        popup.show()
    }
}

/** Opens the More menu from [anchor], wired to this overlay's whole-screen actions. */
internal fun LensActivity.showMoreMenu(anchor: View) {
    val svc = EdgeService.instance
    MoreMenu.show(this, anchor, svc != null,
        longScreenshot = {
            if (svc != null) {
                if (EdgeModes.startLongShot(svc)) dismiss() else toast("A long screenshot is already running")
            }
        },
        liveTranslate = { startLiveTranslate() },
        save = { saveImage(null) },
        share = { shareImage(null) },
        history = { startActivity(android.content.Intent(this, HistoryActivity::class.java)) })
}
