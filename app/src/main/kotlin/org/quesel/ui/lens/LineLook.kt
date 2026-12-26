package org.quesel.ui.lens

import org.quesel.Prefs
import org.quesel.core.settings.LineTint
import org.quesel.runSafely
import org.quesel.ui.Theming

/**
 * How a line over the frozen screen looks, as set in Appearance: [width] in dp, [glow] in percent.
 * The objects' outlines and the circling stroke have their own. Read once per overlay.
 */
internal class LineLook private constructor(kind: String, unset: LineTint, glow: Int, width: Int, time: String, timeUnset: String) {
    private val color = LineTint.of(text("${kind}_color")) ?: unset
    private val custom = if (color != LineTint.CUSTOM) null else Theming.parseColor(text("${kind}_custom"))
    val glow = number("${kind}_glow", glow).coerceIn(0, 100)
    val width = number("${kind}_width", width).coerceIn(1, 16)
    /** After this many milliseconds it is gone; 0: it stays. */
    val lastsMs = (text("${kind}_$time") ?: timeUnset).toLongOrNull()?.coerceIn(0, 60_000) ?: 0L
    /** The line itself is white: only its glow has a colour. */
    val white = color == LineTint.WHITE

    /** The colours to use where the theme's would be [accents]. */
    fun colors(accents: IntArray): IntArray = custom?.let { c -> IntArray(accents.size) { c } } ?: accents

    companion object {
        fun outlines() = LineLook("outline", LineTint.THEME, glow = 80, width = 3, time = "time", timeUnset = "0")
        fun circling() = LineLook("lasso", LineTint.WHITE, glow = 100, width = 5, time = "trace", timeUnset = "0")

        // A value of another type (an old or edited settings file) counts as not set.
        private fun text(key: String) = runSafely { Prefs.sp.getString(key, null) }.getOrNull()
        private fun number(key: String, unset: Int) = runSafely { Prefs.sp.getInt(key, unset) }.getOrDefault(unset)
    }
}
