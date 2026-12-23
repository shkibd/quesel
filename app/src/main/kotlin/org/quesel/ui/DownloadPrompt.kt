package org.quesel.ui

import android.text.format.Formatter
import android.view.View
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.ml.Models
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.QueselOcr
import org.quesel.net.Net
/** Explains what is missing and downloads it only when the user taps. */
internal fun LensActivity.downloadPrompt(ids: List<String>, why: String, then: () -> Unit) {
    if (ids.isEmpty()) { renderer.card(why, null, null); return }
    val total = ids.sumOf { if (it == Models.RUNTIME) Models.runtimeDownloadSize else if (it == QueselOcr.MODEL_DIR) QueselOcrDownload.cachedSize() else Models.pack(it)?.size ?: 0L }
    val names = ids.joinToString(", ") { if (it == Models.RUNTIME) getString(R.string.set_ai_engine, Models.runtimeVersion) else if (it == QueselOcr.MODEL_DIR) getString(R.string.set_quesel_ocr_model_title) else Models.pack(it)?.title ?: it }
    val prompt = layoutInflater.inflate(R.layout.card_download_prompt, results, false)
    prompt.layoutParams = android.widget.LinearLayout.LayoutParams(-1, -2).apply { topMargin = (this@downloadPrompt as android.content.Context).dp(8) }
    val title = prompt.findViewById<TextView>(R.id.prompt_title)
    val detail = prompt.findViewById<TextView>(R.id.prompt_detail)
    val bar = prompt.findViewById<LinearProgressIndicator>(R.id.prompt_progress)
    val btn = prompt.findViewById<MaterialButton>(R.id.prompt_download)
    title.text = why
    val sizeText = if (total > 0) Formatter.formatShortFileSize(this, total) else getString(R.string.set_unknown)
    detail.text = getString(R.string.set_download_prompt_detail, names, sizeText) +
        if (Net.allowed(Feature.MODELS)) "" else getString(R.string.set_download_prompt_blocked)
    addResult(prompt)
    var promptListener: Models.Listener? = null
    fun discard() {
        promptListener?.let { Models.listeners -= it; downloadListeners -= it }
        promptListener = null
    }
    // The prompt goes with the next action; its listener must go too, or a late completion re-runs a captured action.
    prompt.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit
        override fun onViewDetachedFromWindow(v: View) = discard()
    })
    // The prompt belongs to the areas and mode it was made for; a late retry must not run its captured rects against whatever is active.
    val stillWanted = selectionGuard()
    btn.setOnClickListener {
        btn.isEnabled = false; bar.visibility = View.VISIBLE
        val pending = ids.filter { !Models.installed(it) }.toMutableList()
        // One listener per prompt: a retry replaces it, and it goes away once the prompt is gone.
        discard()
        val l = object : Models.Listener {
            override fun onChange(id: String, done: Long, total: Long, error: String?) {
                if (id !in pending || isDestroyed) return
                if (!btn.isAttachedToWindow) { discard(); return }
                if (error != null) { btn.isEnabled = true; btn.text = getString(R.string.set_retry); bar.visibility = View.GONE; snack(error); return }
                if (total > 0) bar.setProgressCompat((done * 1000 / total).toInt(), true)
                if (Models.installed(id)) {
                    pending.remove(id)
                    if (pending.isEmpty()) {
                        discard()
                        bar.isIndeterminate = false
                        bar.setProgressCompat(1000, false)
                        btn.text = getString(R.string.set_installed); btn.isEnabled = false
                        if (stillWanted()) then()
                    } else Models.download(pending[0])
                }
            }
        }
        promptListener = l
        Models.listeners += l; downloadListeners += l
        if (pending.isEmpty()) {
            discard()
            bar.isIndeterminate = false; bar.setProgressCompat(1000, false)
            btn.text = getString(R.string.set_installed); btn.isEnabled = false
            if (stillWanted()) then()
        } else Models.download(pending[0])
    }
}
