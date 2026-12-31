package org.quesel.ui.lens

import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.quesel.R
import org.quesel.core.ml.BatchProgress
import org.quesel.ml.Models
import org.quesel.ui.DownloadBlock
import org.quesel.ui.LensActivity
import org.quesel.ui.ModelChoice
import org.quesel.ui.dp
import org.quesel.ui.downloadSize
import org.quesel.ui.modelName

/**
 * The card in the results that offers the models [ids], or what the user picks of the [choice]. A download the network settings forbid is
 * no failure: the card says which rule it is and its button leads there. What went wrong with a
 * download stays on the card too, beside Retry.
 */
internal class DownloadCard(private val activity: LensActivity, private var ids: List<String>, why: String, choice: ModelChoice?, private val then: () -> Unit) {
    private val card = activity.layoutInflater.inflate(R.layout.card_download_prompt, activity.results, false).apply {
        (layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(8)
    }
    private val group = card.findViewById<ViewGroup>(R.id.choice_group)
    private val state = card.findViewById<TextView>(R.id.prompt_state)
    private val bar = card.findViewById<LinearProgressIndicator>(R.id.prompt_progress)
    private val button = card.findViewById<MaterialButton>(R.id.prompt_download)
    /** The card belongs to the areas and mode it was made for; a late end must not run its captured rects against whatever is active. */
    private val stillWanted = activity.selectionGuard()
    private var listener: Models.Listener? = null

    init {
        val size = downloadSize(ids)
        card.findViewById<TextView>(R.id.prompt_title).text = why
        card.findViewById<TextView>(R.id.prompt_detail).text = if (choice != null) activity.getString(R.string.ov_model_choice_detail) else activity.getString(R.string.set_download_prompt_detail,
            ids.joinToString(", ") { activity.modelName(it) }, if (size > 0) Formatter.formatShortFileSize(activity, size).replace(' ', '\u00a0') else activity.getString(R.string.set_unknown))
        choice?.bind(card.findViewById(R.id.prompt_choice)) { ids = it; offer(null) }
        // The card goes with the next action; its listener must go too, or a late completion re-runs a captured action.
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = discard()
        })
        offer(null)
    }

    fun show() = activity.addResult(card)

    /** Waits for a tap; [error] is why the last try ended. */
    private fun offer(error: String?) {
        discard()
        val block = DownloadBlock.now()
        val text = block?.let { activity.getString(it.waiting) } ?: error
        state.text = text
        state.visibility = if (text == null) View.GONE else View.VISIBLE
        bar.visibility = View.GONE
        pickable(true)
        val setting = block?.setting
        button.setIconResource(if (setting != null) R.drawable.ic_shield else R.drawable.ic_download)
        button.setText(when { setting != null -> R.string.set_setup_review_network; error != null -> R.string.set_retry; else -> R.string.set_download })
        button.setOnClickListener {
            val now = DownloadBlock.now()
            when {
                now == null -> download()
                now.setting != null && now == block -> activity.openSettings(now.setting)
                else -> offer(null) // another reason than the one shown
            }
        }
    }

    private fun download() {
        val batch = BatchProgress()
        val jobs = ids.filter { !Models.installed(it) }.groupBy(Models::job).toMutableMap()
        if (jobs.isEmpty()) { done(); return }
        pickable(false)
        state.visibility = View.GONE
        bar.visibility = View.VISIBLE
        for ((job, parts) in jobs) batch.start(job, downloadSize(parts))
        fun next() { jobs.values.first().forEach(Models::download) }
        val l = Models.Listener { id, done, total, error ->
            if (id !in jobs || activity.isDestroyed) return@Listener
            when {
                error != null -> offer(activity.getString(R.string.set_failed, error))
                Models.running(id) -> {
                    batch.progress(id, done, total)
                    if (total > 0) bar.setProgressCompat((batch.done * 1000 / batch.total.coerceAtLeast(1)).toInt(), true)
                }
                // Ended without its files: removed meanwhile.
                !jobs.getValue(id).all(Models::installed) -> offer(null)
                else -> { jobs -= id; batch.finished(id); if (jobs.isEmpty()) done() else next() }
            }
        }
        listener = l
        Models.listeners += l; activity.downloadListeners += l
        next()
    }

    private fun pickable(on: Boolean) {
        button.isEnabled = on
        for (i in 0 until group.childCount) group.getChildAt(i).isEnabled = on
    }

    private fun done() {
        discard()
        bar.isIndeterminate = false
        bar.setProgressCompat(bar.max, false)
        button.setText(R.string.set_installed); button.isEnabled = false
        if (stillWanted()) then()
    }

    private fun discard() {
        listener?.let { Models.listeners -= it; activity.downloadListeners -= it }
        listener = null
    }
}
