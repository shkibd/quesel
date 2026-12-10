package org.quesel.ui

import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.quesel.R
import kotlin.math.max

/**
 * The host-local top and bottom a floating card on the canvas host may use: below the top
 * controls, above the panel, the floating search bar and the keyboard. Those siblings draw over
 * the canvas host, so a card placed from its region alone can end up under them and out of reach.
 */
fun visibleBand(host: ViewGroup, margin: Int): Pair<Int, Int> {
    val root = host.parent as? ViewGroup ?: return margin to host.height - margin
    val hostLoc = IntArray(2).also { host.getLocationOnScreen(it) }
    var top = -hostLoc[1] // the screen's top edge in host coordinates
    root.findViewById<View>(R.id.top)?.takeIf { it.visibility == View.VISIBLE && it.alpha > 0f }?.let { bar ->
        val loc = IntArray(2).also { bar.getLocationOnScreen(it) }
        top = max(top, loc[1] - hostLoc[1] + bar.height)
    }
    var bottom = host.height
    root.findViewById<View>(R.id.sheet)?.takeIf { it.visibility == View.VISIBLE && it.alpha > 0f }?.let { sheet ->
        val loc = IntArray(2).also { sheet.getLocationOnScreen(it) }
        if (loc[1] < hostLoc[1] + host.height) bottom = minOf(bottom, loc[1] - hostLoc[1])
    }
    // The floating bar's settled position, not its animated one: it slides in after the cards
    // are placed, and a card placed against the start of that slide would end up under it.
    root.findViewById<View>(R.id.float_bar)?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }?.let { bar ->
        val loc = IntArray(2).also { bar.getLocationOnScreen(it) }
        bottom = minOf(bottom, (loc[1] - bar.translationY).toInt() - hostLoc[1])
    }
    ViewCompat.getRootWindowInsets(root)?.getInsets(WindowInsetsCompat.Type.ime())?.bottom?.let { ime ->
        if (ime > 0) bottom = minOf(bottom, root.height - ime - hostLoc[1])
    }
    return (top + margin) to (bottom - margin)
}
