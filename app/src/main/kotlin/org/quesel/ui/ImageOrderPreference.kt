package org.quesel.ui

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference
import org.quesel.net.Engines

/**
 * "Provider order" in Settings → Search. The order lives in one comma-separated preference
 * (see [org.quesel.core.net.ProviderOrder]); dragging is done in [ImageOrderFragment], so this
 * preference only shows the current order and opens that page.
 */
class ImageOrderPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {
    init { isPersistent = false }

    /** Computed on read: setting it while the list binds would ask the list to redraw itself. */
    override fun getSummary(): CharSequence =
        Engines.imageOrder.joinToString(" › ") { Engines.IMAGE_NAMES[it] ?: it }
}
