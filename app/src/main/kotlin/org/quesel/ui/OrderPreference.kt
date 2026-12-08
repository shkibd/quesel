package org.quesel.ui

import android.content.Context
import android.util.AttributeSet
import androidx.preference.Preference

/**
 * A settings row that only shows the current order of a reorderable list; dragging happens in
 * [OrderFragment]. The summary is computed on read, because setting it while the list binds
 * would ask the list to redraw itself.
 */
abstract class OrderSummaryPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {
    init { isPersistent = false }

    protected abstract fun order(): List<String>

    protected abstract fun label(id: String): String

    override fun getSummary(): CharSequence = order().joinToString(" › ") { label(it) }
}

/** "Action order" in Settings → Overlay. */
class ActionOrderPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    OrderSummaryPreference(context, attrs) {
    override fun order() = SelectionActions.order()
    override fun label(id: String) = SelectionActions.label(id)
}

/** "AI chat order" in Settings → AI assistant. */
class ChatOrderPreference @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    OrderSummaryPreference(context, attrs) {
    override fun order() = ChatProviders.order()
    override fun label(id: String) = ChatProviders.label(id)
}
