package org.quesel.ui

import android.widget.ImageView
import org.quesel.Prefs
import org.quesel.R

/**
 * The search bar's screen button: its icon and label follow the "Screen button in the search bar"
 * setting. The action itself stays in the overlay, which holds the frame and the panel.
 */
object ScreenButton {
    fun icon(): Int = when (Prefs.screenButton) {
        "transcribe" -> R.drawable.ic_ocr
        "translate" -> R.drawable.ic_translate
        "chat" -> R.drawable.ic_chat
        else -> R.drawable.ic_image_search
    }

    fun label(): String = when (Prefs.screenButton) {
        "transcribe" -> "Transcribe the screen"
        "translate" -> "Translate the screen"
        "chat" -> "Ask AI about the screen"
        else -> "Search the screen"
    }

    fun bind(view: ImageView) {
        view.setImageResource(icon())
        view.contentDescription = label()
        view.tooltipText = label()
    }
}
