package org.quesel.ui

import org.json.JSONObject

/**
 * Experimental, off by default ("Match search pages to the theme"): repaints the background of a
 * result page shown in the panel with the panel's own colour, so a search page looks like part of
 * the overlay. It only changes colours, through a style sheet and a class on elements that carry
 * the page's own background; it sends nothing and reads only computed background colours.
 *
 * Only a page whose background is already light under a light theme, or dark under a dark one, is
 * repainted: the page's text colours stay as they are, so swapping a white page for a dark panel
 * colour would make its text unreadable. Pages follow the app's light or dark theme themselves
 * where they support it.
 */
object PageTheme {
    /** The script for a page; [bg] is the panel colour (ARGB). */
    fun script(bg: Int): String {
        val css = String.format("#%06X", bg and 0xFFFFFF)
        val rgb = "[${(bg shr 16) and 255},${(bg shr 8) and 255},${bg and 255}]"
        return "($PAGE_THEME_JS)(${JSONObject.quote(css)}, $rgb)"
    }
}
