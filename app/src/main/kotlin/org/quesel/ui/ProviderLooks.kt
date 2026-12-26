package org.quesel.ui

import android.content.Context
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ui.ProviderLook
import org.quesel.runSafely
import org.quesel.ui.lens.ResultKind

/** Whether a row of providers shows icon, name or both: one choice for all, and one for a single provider. */
object ProviderLooks {
    private const val KEY = "provider_looks"

    private fun stored(key: String): String? = runSafely { Prefs.sp.getString(key, null) }.getOrNull()

    /** The choice for all of them. */
    val usual: ProviderLook get() = ProviderLook.of(stored("provider_look")) ?: ProviderLook.BOTH

    /** What the user picked for this provider alone; null: it looks like the others. */
    fun chosen(kind: ResultKind, id: String): ProviderLook? = ProviderLook.parse(stored(KEY).orEmpty())["${kind.id}/$id"]

    fun of(kind: ResultKind, id: String?): ProviderLook = id?.let { chosen(kind, it) } ?: usual

    fun choose(kind: ResultKind, id: String, look: ProviderLook?) {
        val now = ProviderLook.parse(stored(KEY).orEmpty())
        val key = "${kind.id}/$id"
        Prefs.put(KEY, ProviderLook.store(if (look == null) now - key else now + (key to look)).ifEmpty { null })
    }

    fun label(ctx: Context, look: ProviderLook): String = ctx.getString(when (look) {
        ProviderLook.BOTH -> R.string.set_look_both
        ProviderLook.ICON -> R.string.set_look_icon
        ProviderLook.NAME -> R.string.set_look_name
    })
}
