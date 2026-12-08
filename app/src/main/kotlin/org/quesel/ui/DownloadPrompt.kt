package org.quesel.ui

import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.quesel.R
import org.quesel.ml.Models
import org.quesel.net.Net

/** Explains what is missing and downloads it only when the user taps. */
internal fun LensActivity.downloadPrompt(ids: List<String>, why: String, then: () -> Unit) {
    if (ids.isEmpty()) { card(why, null, null); return }
    val total = ids.sumOf { if (it == Models.RUNTIME) Models.runtimeDownloadSize else Models.pack(it)?.size ?: 0 }
    val names = ids.joinToString(", ") { if (it == Models.RUNTIME) "AI engine (ONNX Runtime ${Models.runtimeVersion})" else Models.pack(it)?.title ?: it }
    val (_, inner) = cardView()
    inner.addView(tv(why, com.google.android.material.R.attr.textAppearanceTitleSmall))
    inner.addView(tv("One-time download, then it works offline: $names · ${Formatter.formatShortFileSize(this, total)}" +
        if (Net.allowed(Net.MODELS)) "" else "\nModel downloads are currently blocked by your network settings.",
        com.google.android.material.R.attr.textAppearanceBodySmall, com.google.android.material.R.attr.colorOnSurfaceVariant))
    val bar = LinearProgressIndicator(this).apply { max = 1000; visibility = View.GONE }
    inner.addView(bar)
    val btn = button("Download", R.drawable.ic_download) {}
    inner.addView(LinearLayout(this).apply { gravity = Gravity.END; addView(btn) })
    var promptListener: Models.Listener? = null
    // The prompt belongs to the areas and mode it was made for: by the time the download ends
    // the user may have selected, switched to or removed another area, and the retry must not
    // then run its captured rects against whatever is active.
    val stillWanted = selectionGuard()
    btn.setOnClickListener {
        btn.isEnabled = false; bar.visibility = View.VISIBLE
        val pending = ids.filter { !Models.installed(it) }.toMutableList()
        // One listener per prompt: a retry replaces it, and it goes away once the download is done.
        promptListener?.let { Models.listeners -= it; downloadListeners -= it }
        val l = object : Models.Listener {
            override fun onChange(id: String, done: Long, total: Long, error: String?) {
                if (id !in pending || isDestroyed) return
                if (error != null) { btn.isEnabled = true; btn.text = "Retry"; toast(error); return }
                if (total > 0) bar.setProgressCompat((done * 1000 / total).toInt(), true)
                if (Models.installed(id)) {
                    pending.remove(id)
                    if (pending.isEmpty()) {
                        Models.listeners -= this; downloadListeners -= this
                        if (stillWanted()) then()
                    } else Models.download(pending[0])
                }
            }
        }
        promptListener = l
        Models.listeners += l; downloadListeners += l
        if (pending.isEmpty()) { if (stillWanted()) then() } else Models.download(pending[0])
    }
}
