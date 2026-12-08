package org.quesel.ui

import android.content.Context
import android.util.AttributeSet
import org.quesel.net.Engines

/**
 * "Provider order" in Settings → Search. The order lives in one comma-separated preference
 * (see [org.quesel.core.net.ProviderOrder]); dragging is done in [ImageOrderFragment], so this
 * preference only shows the current order and opens that page.
 */
class ImageOrderPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : OrderSummaryPreference(context, attrs) {
    override fun order() = Engines.imageOrder
    override fun label(id: String) = Engines.IMAGE_NAMES[id] ?: id
}
