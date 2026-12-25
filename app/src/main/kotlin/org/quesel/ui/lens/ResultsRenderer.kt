package org.quesel.ui.lens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import org.quesel.R
import org.quesel.core.audio.Song
import org.quesel.ml.Code
import org.quesel.net.WebResult
import org.quesel.ui.EntityFinder
import org.quesel.ui.Markdown
import org.quesel.ui.Opt
import org.quesel.ui.dp
import org.quesel.ui.keepText
import org.quesel.ui.options
import org.quesel.ui.themeColor

/**
 * Builds everything that appears in the panel's result column: sections, notes, status lines,
 * text cards, plain cards, code results and the action chips. It owns no state; the callers own
 * what is shown, and [results] hands it the column.
 */
class ResultsRenderer(
    val context: Context,
    private val results: () -> LinearLayout,
    private val actions: () -> android.view.ViewGroup,
    private val copy: (String) -> Unit,
    private val share: (String) -> Unit,
    private val open: (String) -> Unit,
    private val openCode: (Code, Intent) -> Unit,
    private val raise: () -> Unit,
    /** Takes how an answer came about: who gave it, how fast, what was sent for it. */
    val answered: (String) -> Unit,
) {
    fun add(v: View) { results().addView(v) }

    fun clear() { results().removeAllViews() }

    fun section(title: String, parent: ViewGroup = results()) = parent.addView(
        textView(title, com.google.android.material.R.attr.textAppearanceTitleSmall, androidx.appcompat.R.attr.colorPrimary)
            .apply { setPadding(0, context.dp(16), 0, context.dp(6)) },
    )

    fun note(text: String) = results().addView(
        textView(text, com.google.android.material.R.attr.textAppearanceBodyMedium,
            com.google.android.material.R.attr.colorOnSurfaceVariant).apply { setPadding(0, context.dp(12), 0, 0) },
    )

    fun status(text: String) = results().addView(
        textView(text, com.google.android.material.R.attr.textAppearanceLabelSmall,
            com.google.android.material.R.attr.colorOnSurfaceVariant).apply { setPadding(0, context.dp(8), 0, 0) },
    )

    /** A result card; [markdown] renders an AI answer's formatting (Copy still copies plain text). */
    fun textCard(text: String, markdown: Boolean = false, share: Boolean = false) {
        val inner = card()
        val shown = if (markdown) Markdown.render(context, text) else text
        inner.addView(textView(shown, com.google.android.material.R.attr.textAppearanceBodyLarge).apply {
            setTextIsSelectable(true); keepText()
        })
        val row = buttonRow(inner)
        row.addView(button(context.getString(R.string.ov_copy), R.drawable.ic_copy) { copy(shown.toString()) })
        if (share) row.addView(button(context.getString(R.string.ov_share), R.drawable.ic_share) { this.share(text) })
        inner.addView(row)
    }

    fun card(text: String, action: String?, fn: (() -> Unit)?) = cardIn(results(), text, action, fn)

    /** [card] into a stacked area section instead of the live column. */
    fun cardIn(parent: ViewGroup, text: String, action: String?, fn: (() -> Unit)?) {
        val inner = card(parent)
        inner.addView(textView(text, com.google.android.material.R.attr.textAppearanceBodyMedium))
        if (action != null && fn != null) inner.addView(buttonRow(inner).apply { addView(button(action, null, fn)) })
    }

    fun setActions(vararg a: Triple<String, Int, () -> Unit>) =
        actions().actionTiles(context, a.map { (label, icon, fn) -> Opt.Action(label, icon, fn) })

    fun setOptions(vararg o: Opt) = actions().actionTiles(context, o.toList())

    fun showCodes(codes: List<Code>, replace: Boolean, open: Boolean = true) {
        if (replace) results().removeAllViews()
        for (c in codes) {
            section(c.format.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() })
            val inner = card()
            inner.addView(textView(c.text, com.google.android.material.R.attr.textAppearanceBodyLarge).apply {
                setTextIsSelectable(true); keepText()
            })
            val row = buttonRow(inner)
            EntityFinder.forCode(c.text).take(2).forEach { a ->
                row.addView(button(a.label, R.drawable.ic_open) { openCode(c, a.intent) })
            }
            row.addView(button(context.getString(R.string.ov_copy), R.drawable.ic_copy) { copy(c.text) })
            inner.addView(row)
        }
        if (open) raise()
    }

    /** A song a sound search named: its title large, then artist and album. */
    fun songCard(song: Song) {
        val inner = card()
        inner.addView(textView(song.title, com.google.android.material.R.attr.textAppearanceTitleLarge).apply {
            setTextIsSelectable(true); keepText()
        })
        if (song.artist.isNotEmpty()) inner.addView(textView(song.artist, com.google.android.material.R.attr.textAppearanceBodyLarge))
        if (song.album.isNotEmpty() && song.album != song.title) inner.addView(textView(song.album,
            com.google.android.material.R.attr.textAppearanceBodyMedium, com.google.android.material.R.attr.colorOnSurfaceVariant))
        inner.addView(buttonRow(inner).apply {
            addView(button(context.getString(R.string.ov_copy), R.drawable.ic_copy) { copy(song.query) })
        })
    }

    fun webResult(w: WebResult) {
        val inner = card()
        inner.addView(textView(w.title, com.google.android.material.R.attr.textAppearanceTitleSmall))
        inner.addView(textView(Uri.parse(w.url).host ?: w.url, com.google.android.material.R.attr.textAppearanceLabelSmall,
            androidx.appcompat.R.attr.colorPrimary))
        if (w.snippet.isNotBlank()) inner.addView(
            textView(w.snippet.take(220), com.google.android.material.R.attr.textAppearanceBodySmall,
                com.google.android.material.R.attr.colorOnSurfaceVariant).apply { setPadding(0, 0, 0, context.dp(4)) },
        )
        (inner.parent as? MaterialCardView)?.setOnClickListener { open(w.url) }
    }

    /** A filled card with an empty content column; the caller adds the views. */
    private fun card(parent: ViewGroup = results()): LinearLayout {
        val card = android.view.LayoutInflater.from(context).inflate(R.layout.item_result_card, parent, false) as MaterialCardView
        card.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = context.dp(8) }
        parent.addView(card)
        return card.findViewById(R.id.result_card_content)
    }

    private fun buttonRow(parent: LinearLayout): LinearLayout =
        android.view.LayoutInflater.from(context).inflate(R.layout.item_result_actions, parent, false) as LinearLayout

    private fun button(label: String, icon: Int?, fn: () -> Unit) =
        MaterialButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            text = label; icon?.let { setIconResource(it) }; setOnClickListener { fn() }
        }

    private fun textView(text: CharSequence, styleAttr: Int,
                         colorAttr: Int = com.google.android.material.R.attr.colorOnSurface): TextView {
        val view = MaterialTextView(context, null, 0)
        val value = TypedValue(); context.theme.resolveAttribute(styleAttr, value, true)
        view.setTextAppearance(value.resourceId)
        view.setTextColor(context.themeColor(colorAttr))
        view.text = text
        return view
    }
}
