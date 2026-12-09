package org.quesel.core.ui

import org.quesel.core.mt.MtLanguages
import java.util.Locale

/** Where the bottom sheet's top edge settles in a container of [height] pixels. */
enum class SheetEdge { HIDDEN, COLLAPSED, HALF, EXPANDED }

/**
 * Pure panel geometry and labels, so the compact-bar threshold and the sheet's resting position
 * can be tested on the JVM instead of only reasoned about on a phone.
 */
object LensLayout {
    /** Phones at or below this width get the compact floating-bar labels. */
    const val NARROW_DP = 340

    fun narrow(widthDp: Int): Boolean = widthDp <= NARROW_DP

    /** "Auto → EN", or just the target on a bar too narrow for the full label. */
    fun barLanguageLabel(source: String?, target: String, narrow: Boolean): String =
        if (narrow) target.substringBefore('-').uppercase(Locale.ROOT) else languageLabel(source, target)

    fun languageLabel(source: String?, target: String): String = MtLanguages.pairLabel(source, target)

    /**
     * The panel's top edge for [edge]. [height] is the container height, [halfRatio] the
     * BottomSheetBehavior half-expanded ratio, [expandedOffset] its top inset and [peekHeight]
     * the collapsed height.
     */
    fun panelTop(edge: SheetEdge, height: Int, halfRatio: Float, expandedOffset: Int, peekHeight: Int): Int = when (edge) {
        SheetEdge.HIDDEN -> height
        SheetEdge.COLLAPSED -> height - peekHeight
        SheetEdge.HALF -> (height * (1 - halfRatio)).toInt()
        SheetEdge.EXPANDED -> expandedOffset
    }
}
