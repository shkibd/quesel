package org.quesel.net

import org.quesel.App
import org.quesel.OwnSearches
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.OwnSearch
import org.quesel.core.net.ProviderOrder
import org.quesel.core.net.TextEngine
import org.quesel.runSafely
import org.quesel.ui.lens.ResultKind

/**
 * The services of a kind of search, built in and added by the user: their order, which of them
 * are offered, and the one searches go to. Every id is a [TextEngine] or [ImageProvider] id or
 * that of an [OwnSearch].
 */
enum class SearchList(val kind: ResultKind, private val key: String, private val usuallyHidden: String) {
    /** Ecosia and Qwant were only offered to those who had chosen them; they can be switched on. */
    WEB(ResultKind.TEXT, "text", "${TextEngine.ECOSIA.id},${TextEngine.QWANT.id}"),
    IMAGE(ResultKind.IMAGE, "image", "");

    val image get() = this == IMAGE
    /** Where the order is stored. */
    val orderKey get() = "${key}_order"

    private fun stored(name: String): String? = runSafely { Prefs.sp.getString("${key}_$name", null) }.getOrNull()

    private val builtIn: List<Pair<String, String>> get() =
        if (image) ImageProvider.entries.filter { it != ImageProvider.CUSTOM }.map { it.id to it.label }
        else TextEngine.entries.filter { it != TextEngine.SEARXNG && it != TextEngine.CUSTOM }.map { it.id to it.label }

    /** Every service in the user's order; one it does not know comes last. */
    val order: List<String> get() =
        ProviderOrder.resolve(stored("order"), builtIn.map { it.first } + OwnSearches.all.filter { it.image == image }.map { it.id })

    /** The service a search goes to when none is picked for it. */
    val chosen: String get() = if (image) Prefs.imageEngine else Prefs.textEngine

    fun own(id: String): OwnSearch? = OwnSearches.get(image, id)

    /** What [id] is called, also in the history after it was removed. */
    fun name(id: String): String = own(id)?.name ?: (if (image) ImageProvider.of(id)?.label else TextEngine.of(id)?.label)
        ?: if (OwnSearch.isOwn(id)) App.instance.getString(R.string.set_service_removed) else id.replaceFirstChar { it.uppercase() }

    /** The services offered beside results, with names; [current] is among them even when switched off. */
    fun offered(current: String = chosen): List<Pair<String, String>> {
        val on = ProviderOrder.offered(order, hidden, chosen)
        return order.filter { it in on || it == current }.map { it to name(it) }
    }

    private val hidden: String get() = stored("hidden") ?: usuallyHidden

    fun isOffered(id: String): Boolean = id == chosen || id !in hidden.split(',')

    fun offer(id: String, on: Boolean) {
        val now = hidden.split(',').filter { it.isNotEmpty() && it != id }
        Prefs.put("${key}_hidden", (if (on) now else now + id).joinToString(","))
    }

    /** Searches go to [id] from now on, which is then offered for good. */
    fun choose(id: String) { offer(id, true); Prefs.put("${key}_engine", id) }

    /** Forgets a service the user added; when searches went to it, they go to the next one offered. */
    fun remove(service: OwnSearch) {
        val wasChosen = service.id == chosen
        OwnSearches.delete(service)
        if (wasChosen) offered().firstOrNull()?.let { choose(it.first) }
    }
}
