package org.quesel.ui

import com.google.android.material.button.MaterialButton
import org.quesel.Prefs
import org.quesel.core.settings.ScreenAction
import org.quesel.R

/**
 * The search bar's screen button: its icon and label follow the "Screen button in the search bar"
 * setting. The action itself stays in the overlay, which holds the frame and the panel.
 */
object ScreenButton {
    /** The setting, parsed once per use; an unknown stored action searches the screen image. */
    private fun action() = Prefs.screenAction

    fun icon(): Int = when (action()) {
        ScreenAction.TRANSCRIBE -> R.drawable.ic_ocr
        ScreenAction.TRANSLATE -> R.drawable.ic_translate
        ScreenAction.CHAT -> R.drawable.ic_chat
        ScreenAction.IMAGE -> R.drawable.ic_image_search
    }

    fun label(): String = when (action()) {
        ScreenAction.TRANSCRIBE -> "Transcribe the screen"
        ScreenAction.TRANSLATE -> "Translate the screen"
        ScreenAction.CHAT -> "Ask AI about the screen"
        ScreenAction.IMAGE -> "Search the screen"
    }

    fun bind(view: MaterialButton) {
        view.setIconResource(icon())
        view.contentDescription = label()
        view.tooltipText = label()
    }
}
