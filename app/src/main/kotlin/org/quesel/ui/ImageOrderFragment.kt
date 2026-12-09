package org.quesel.ui

import org.quesel.R
import org.quesel.net.Engines

/**
 * Settings → Search → Provider order: the reverse image search providers in the user's order.
 * The first provider is offered first in the overlay's chip row; with "If the upload fails…" on,
 * the provider after the chosen one is tried once.
 */
class ImageOrderFragment : OrderFragment() {
    override val prefKey get() = "image_order"
    override val intro get() = getString(R.string.set_image_order_intro)
    override fun current() = Engines.imageOrder
    override fun label(id: String) = Engines.IMAGE_NAMES[id] ?: id
}
