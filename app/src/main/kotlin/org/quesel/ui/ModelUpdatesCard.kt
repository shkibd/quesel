package org.quesel.ui

import android.text.format.Formatter
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.R
import org.quesel.ml.ModelUpdates
import org.quesel.ml.Models
import org.quesel.ml.Outlines
import org.quesel.ml.QueselOcr

/**
 * The card on the quick setup page with the models an older app version left: a newer version to
 * download, or models to remove. It is only there while there is something to do. [start] begins
 * the downloads and [changed] is called when an offer was turned down.
 */
internal class ModelUpdatesCard(private val page: QuickSetupFragment, root: View,
                                private val start: (List<String>) -> Unit, private val changed: () -> Unit) {
    private val card = root.findViewById<View>(R.id.updates_card)
    private val list = root.findViewById<LinearLayout>(R.id.updates_list)
    private val states = HashMap<String, TextView>()
    /** Being removed; their rows wait for the end of it. */
    private val removing = HashSet<String>()

    fun show(items: List<ModelUpdates.Item>) {
        removing.retainAll(items.flatMapTo(HashSet()) { it.ids })
        card.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        list.removeAllViews(); states.clear()
        for (item in items) list.addView(row(item))
    }

    /** Progress of the download of [id], or null when it is not known yet. */
    fun progress(id: String, percent: Int?, total: Long) {
        states[id]?.text = if (percent == null) page.getString(R.string.set_starting_download)
            else page.getString(R.string.set_downloading_progress, percent, size(total))
    }

    private fun row(item: ModelUpdates.Item): View {
        val row = page.layoutInflater.inflate(R.layout.item_model_update, list, false)
        val id = item.ids.first()
        val title = title(item)
        val state = row.findViewById<TextView>(R.id.update_summary)
        row.findViewById<TextView>(R.id.update_title).text = title
        val busy = item.ids.any { it in removing } || Models.running(id)
        state.text = when {
            item.ids.any { it in removing } -> page.getString(R.string.set_removing)
            busy -> page.getString(R.string.set_starting_download)
            else -> summary(item)
        }
        states[id] = state
        val update = row.findViewById<MaterialButton>(R.id.update_action)
        val other = row.findViewById<MaterialButton>(R.id.update_other)
        update.visibility = if (item.kind == ModelUpdates.Kind.UNUSED) View.GONE else View.VISIBLE
        update.isEnabled = !busy; other.isEnabled = !busy
        update.contentDescription = page.getString(R.string.set_update_of, title)
        update.setOnClickListener { update.isEnabled = false; other.isEnabled = false; start(item.ids) }
        if (item.kind == ModelUpdates.Kind.SUCCESSOR) {
            other.setText(R.string.set_not_now)
            other.setOnClickListener { ModelUpdates.decline(item); changed() }
        } else {
            other.setText(R.string.set_remove)
            other.setOnClickListener { remove(item, title) { state.setText(R.string.set_removing); update.isEnabled = false; other.isEnabled = false } }
        }
        return row
    }

    private fun remove(item: ModelUpdates.Item, title: String, started: () -> Unit) {
        MaterialAlertDialogBuilder(page.requireContext()).setTitle(title).setMessage(R.string.set_remove_model_message)
            .setPositiveButton(R.string.set_remove) { _, _ -> removing += item.ids; started(); item.ids.forEach(Models::delete) }
            .setNegativeButton(R.string.set_cancel, null).show()
    }

    private fun title(item: ModelUpdates.Item): String {
        val id = item.ids.first()
        return when {
            id == QueselOcr.MODEL_DIR -> page.getString(R.string.set_quesel_ocr_model_title)
            id == Models.RUNTIME -> page.getString(R.string.set_ai_engine, Models.runtimeVersion)
            id == Outlines.PACK -> page.getString(R.string.set_setup_object_model)
            item.kind == ModelUpdates.Kind.UNUSED -> page.getString(R.string.set_update_classic)
            else -> Models.pack(id)?.title ?: id
        }
    }

    private fun summary(item: ModelUpdates.Item): String {
        val bytes = size(item.bytes)
        return when (item.kind) {
            ModelUpdates.Kind.OUTDATED -> page.getString(R.string.set_update_newer, bytes)
            ModelUpdates.Kind.SUCCESSOR -> page.getString(if (item.ids.first() == Outlines.PACK) R.string.set_update_objects else R.string.set_update_ocr, bytes)
            ModelUpdates.Kind.UNUSED -> page.getString(if (item.ids.first() == Models.RUNTIME) R.string.set_update_unused_runtime else R.string.set_update_unused_ocr, bytes)
        }
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(page.requireContext(), bytes)
}
