package org.quesel.ui.lens

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.net.toUri
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.button.MaterialButton
import org.quesel.R
import org.quesel.core.net.LinkResult
import org.quesel.core.net.PageOverview
import org.quesel.core.net.PageResult
import org.quesel.core.net.PageResults
import org.quesel.core.net.PictureResult
import org.quesel.ui.Markdown

/** A row of the list; the layout is its view type. */
internal sealed class GoogleRow(@param:LayoutRes val layout: Int) {
    data class Overview(val overview: PageOverview) : GoogleRow(R.layout.item_google_overview)
    data class Heading(val text: Int) : GoogleRow(R.layout.item_google_heading)
    data class Picture(val result: PictureResult) : GoogleRow(R.layout.item_google_picture)
    data class Link(val result: LinkResult) : GoogleRow(R.layout.item_google_link)
}

/** The list of [GoogleResults]: the AI Overview, the pictures in columns, then the web results. */
internal class GoogleResultsAdapter(private val context: Context, private val onOpen: (String) -> Unit) :
    ListAdapter<GoogleRow, GoogleResultsAdapter.Holder>(Diff) {
    private val pictures = ResultPictures(context)
    /** The overview is folded to a few lines until the user wants all of it. */
    private var unfolded = false

    class Holder(view: View) : RecyclerView.ViewHolder(view)

    fun submit(page: PageResults, done: () -> Unit) {
        val rows = ArrayList<GoogleRow>()
        page.overview?.let { rows += GoogleRow.Overview(it) }
        // Google mixes a few web results into the pictures: here each kind has its own part.
        val (images, links) = page.results.partition { it is PictureResult }
        // Alone on the page, the pictures already have the tab's name above them.
        if (images.isNotEmpty() && rows.size + links.size > 0) rows += GoogleRow.Heading(R.string.ov_google_pictures)
        images.filterIsInstance<PictureResult>().mapTo(rows) { GoogleRow.Picture(it) }
        if (links.isNotEmpty()) rows += GoogleRow.Heading(R.string.ov_google_links)
        links.filterIsInstance<LinkResult>().mapTo(rows) { GoogleRow.Link(it) }
        submitList(rows, done)
    }

    fun clear() { unfolded = false; pictures.clear(); submitList(null) }

    override fun getItemViewType(position: Int) = getItem(position).layout

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false)
        (view.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = viewType != R.layout.item_google_picture
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val view = holder.itemView
        when (val row = getItem(position)) {
            is GoogleRow.Heading -> (view as TextView).setText(row.text)
            is GoogleRow.Overview -> overview(view, row.overview)
            is GoogleRow.Picture -> {
                result(view, row.result)
                view.findViewById<RatioImageView>(R.id.google_image).apply {
                    ratio = if (row.result.width > 0 && row.result.height > 0) row.result.height.toFloat() / row.result.width else 1f
                    pictures.show(this, row.result.image)
                }
            }
            is GoogleRow.Link -> result(view, row.result)
        }
    }

    private fun result(view: View, r: PageResult) {
        view.findViewById<TextView>(R.id.google_title).text = r.title
        view.findViewById<TextView>(R.id.google_site).text = r.site.ifEmpty { r.url.toUri().host.orEmpty() }
        view.findViewById<TextView>(R.id.google_extra)?.apply { text = r.extra; isVisible = r.extra.isNotEmpty() }
        icon(view.findViewById(R.id.google_icon), r.icon)
        view.setOnClickListener { onOpen(r.url) }
    }

    private fun icon(into: ImageView, url: String) { into.isVisible = url.isNotEmpty(); pictures.show(into, url) }

    private fun overview(view: View, o: PageOverview) {
        view.findViewById<TextView>(R.id.google_overview_title).text = o.title.ifEmpty { context.getString(R.string.ov_google_overview) }
        val text = view.findViewById<TextView>(R.id.google_overview_text)
        text.text = Markdown.render(context, o.text)
        val more = view.findViewById<MaterialButton>(R.id.google_overview_more)
        fun fold() {
            text.maxLines = if (unfolded) Int.MAX_VALUE else FOLDED_LINES
            more.setText(if (unfolded) R.string.ov_google_less else R.string.ov_google_more)
        }
        fold()
        // Whether there is more to show is only known once the text has a width.
        text.doOnNextLayout { text.post { more.isVisible = unfolded || (text.layout?.run { getEllipsisCount(lineCount - 1) } ?: 0) > 0 } }
        more.setOnClickListener { unfolded = !unfolded; fold() }
        view.findViewById<TextView>(R.id.google_overview_note).apply { this.text = o.note; isVisible = o.note.isNotEmpty() }
        val row = view.findViewById<ViewGroup>(R.id.google_sources)
        row.removeAllViews()
        for (s in o.sources.take(MAX_SOURCES)) {
            val card = LayoutInflater.from(context).inflate(R.layout.item_google_source, row, false)
            result(card, s)
            row.addView(card)
        }
        (row.parent as View).isVisible = o.sources.isNotEmpty()
    }

    private object Diff : DiffUtil.ItemCallback<GoogleRow>() {
        override fun areItemsTheSame(a: GoogleRow, b: GoogleRow) = when {
            a is GoogleRow.Picture && b is GoogleRow.Picture -> a.result.url == b.result.url && a.result.title == b.result.title
            a is GoogleRow.Link && b is GoogleRow.Link -> a.result.url == b.result.url
            a is GoogleRow.Overview && b is GoogleRow.Overview -> true
            else -> a == b
        }
        override fun areContentsTheSame(a: GoogleRow, b: GoogleRow) = a == b
    }

    private companion object {
        const val FOLDED_LINES = 6
        const val MAX_SOURCES = 12
    }
}
