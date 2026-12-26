package org.quesel.ui.lens

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import androidx.core.net.toUri
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.button.MaterialButton
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.core.net.LinkResult
import org.quesel.core.net.PageOverview
import org.quesel.core.net.PageResult
import org.quesel.core.net.PageResults
import org.quesel.core.net.PictureResult
import org.quesel.ui.Markdown

/** A row of the list; the layout is its view type. */
internal sealed class ResultRow(@param:LayoutRes val layout: Int) {
    data class Overview(val overview: PageOverview) : ResultRow(R.layout.item_found_overview)
    /** An AI Mode answer, by its [turn] in the conversation. */
    data class Answer(val turn: Int, val answer: PageOverview) : ResultRow(R.layout.item_found_overview)
    data class Question(val text: String) : ResultRow(R.layout.item_found_question)
    /** AI Mode is at work, and [text] says what it does. */
    data class Working(@param:StringRes val text: Int) : ResultRow(R.layout.item_found_working)
    data class Heading(val text: Int) : ResultRow(R.layout.item_found_heading)
    data class Picture(val result: PictureResult) : ResultRow(R.layout.item_found_picture)
    data class Link(val result: LinkResult) : ResultRow(R.layout.item_found_link)
    /** Asks for the results after these, which are at [url]; "" while they load. */
    data class More(val url: String) : ResultRow(R.layout.item_found_more)
}

/** The list of [NativeResults]: the AI Overview, the pictures in columns, then the web results; or an AI Mode conversation. */
internal class ResultsAdapter(private val context: Context, feature: () -> Feature, private val onOpen: (String) -> Unit, private val onMore: (String) -> Unit) :
    ListAdapter<ResultRow, ResultsAdapter.Holder>(Diff) {
    private val pictures = ResultPictures(context, feature)
    /** The overview is folded to a few lines until the user wants all of it. */
    private var unfolded = false
    /** The overview comes into a list that is already there, and grows into it. */
    private var arriving = false
    private var list: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { list = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { list = null }

    class Holder(view: View) : RecyclerView.ViewHolder(view)

    /** Shows [page]; [end] is the last row, if any. */
    fun submit(page: PageResults, picturesFirst: Boolean, end: ResultRow?, done: () -> Unit) {
        val rows = ArrayList<ResultRow>()
        page.overview?.let { rows += ResultRow.Overview(it) }
        arriving = page.overview != null && currentList.isNotEmpty() && currentList.none { it is ResultRow.Overview }
        // The sites mix web results and pictures: here each kind has its own part.
        val images = page.results.filterIsInstance<PictureResult>().map { ResultRow.Picture(it) }
        val links = page.results.filterIsInstance<LinkResult>().map { ResultRow.Link(it) }
        // Alone on the page, results already have the tab's or the site's name above them.
        fun part(title: Int, part: List<ResultRow>) {
            if (part.isNotEmpty() && page.results.size + rows.size > part.size) rows += ResultRow.Heading(title)
            rows += part
        }
        if (picturesFirst) part(R.string.ov_found_pictures, images)
        part(R.string.ov_found_links, links)
        if (!picturesFirst) part(R.string.ov_found_images, images)
        if (end != null) rows += end
        submitList(rows, done)
    }

    /** Shows a conversation's [answers]; [question] has the user's words, [working] says that the last answer is not complete. */
    fun converse(answers: List<PageOverview>, question: (Int) -> String?, working: ResultRow.Working?, done: () -> Unit) {
        val rows = ArrayList<ResultRow>()
        answers.forEachIndexed { turn, answer ->
            // The page's own heading for a turn that was not asked here.
            (question(turn) ?: answer.title.takeIf { turn > 0 })?.let { rows += ResultRow.Question(it) }
            if (answer.text.isNotEmpty()) rows += ResultRow.Answer(turn, answer)
        }
        if (working != null) {
            question(answers.size)?.let { rows += ResultRow.Question(it) } // the page has not taken it up yet
            rows += working
        }
        submitList(rows, done)
    }

    /** Where the last question is, to bring it into view. */
    fun lastQuestion(): Int = currentList.indexOfLast { it is ResultRow.Question }

    /** Another page is coming: nothing of this one stays, except for pictures both may show. */
    fun renew() { unfolded = false; arriving = false; submitList(null) }

    fun clear() { renew(); pictures.clear() }

    override fun getItemViewType(position: Int) = getItem(position).layout

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(viewType, parent, false)
        (view.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = viewType != R.layout.item_found_picture
        return Holder(view)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val view = holder.itemView
        when (val row = getItem(position)) {
            is ResultRow.Heading -> (view as TextView).setText(row.text)
            is ResultRow.Overview -> {
                // A row that is on screen keeps its height for a moment; one from the pool has none to keep.
                val from = if (arriving) 0 else view.height.takeIf { view.isAttachedToWindow && it > 0 }
                arriving = false
                overview(view, row.overview)
                if (from != null) view.growRow(from, rowWidth(view))
            }
            is ResultRow.Answer -> written(view, row.answer, context.getString(R.string.ov_google_ai_mode), Int.MAX_VALUE)
            is ResultRow.Question -> view.findViewById<TextView>(R.id.found_question).text = row.text
            is ResultRow.Working -> view.findViewById<TextView>(R.id.found_working_text).setText(row.text)
            is ResultRow.Picture -> {
                result(view, row.result)
                view.findViewById<RatioImageView>(R.id.found_image).apply {
                    ratio = if (row.result.width > 0 && row.result.height > 0) row.result.height.toFloat() / row.result.width else 1f
                    pictures.show(this, row.result.image)
                }
            }
            is ResultRow.Link -> result(view, row.result)
            is ResultRow.More -> (view as MaterialButton).apply {
                isEnabled = row.url.isNotEmpty()
                setText(if (isEnabled) R.string.ov_found_next else R.string.ov_found_loading)
                setOnClickListener { onMore(row.url) }
            }
        }
    }

    override fun onViewAttachedToWindow(holder: Holder) { if (holder.itemViewType == R.layout.item_found_working) holder.itemView.pulse(true) }
    override fun onViewDetachedFromWindow(holder: Holder) { if (holder.itemViewType == R.layout.item_found_working) holder.itemView.pulse(false) }

    private fun result(view: View, r: PageResult) {
        view.findViewById<TextView>(R.id.found_title).text = r.title
        view.findViewById<TextView>(R.id.found_site).text = r.site.ifEmpty { r.url.toUri().host.orEmpty() }
        view.findViewById<TextView>(R.id.found_extra)?.apply { text = r.extra; isVisible = r.extra.isNotEmpty() }
        icon(view.findViewById(R.id.found_icon), r.icon)
        view.setOnClickListener { onOpen(r.url) }
    }

    private fun icon(into: ImageView, url: String) { into.isVisible = url.isNotEmpty(); pictures.show(into, url) }

    /** The width a row has in the list, 0 before the list was laid out. */
    private fun rowWidth(row: View): Int {
        val list = list ?: return 0
        val margins = (row.layoutParams as? ViewGroup.MarginLayoutParams)?.run { leftMargin + rightMargin } ?: 0
        return (list.width - list.paddingLeft - list.paddingRight - margins).coerceAtLeast(0)
    }

    private fun overview(view: View, o: PageOverview) {
        written(view, o, context.getString(R.string.ov_google_overview), if (unfolded) Int.MAX_VALUE else FOLDED_LINES)
        val text = view.findViewById<TextView>(R.id.found_overview_text)
        val more = view.findViewById<MaterialButton>(R.id.found_overview_more)
        more.setText(if (unfolded) R.string.ov_found_less else R.string.ov_found_more)
        // Whether there is more to show is only known once the text has a width.
        fun sync() { more.isVisible = unfolded || (text.layout?.run { getEllipsisCount(lineCount - 1) } ?: 0) > 0 }
        val width = rowWidth(view)
        if (width > 0) { view.heightAt(width); sync() } else text.doOnNextLayout { text.post(::sync) }
        more.setOnClickListener {
            val from = view.height
            unfolded = !unfolded
            overview(view, o)
            view.growRow(from, rowWidth(view))
        }
    }

    /** A text Google wrote, with its sources: the AI Overview or an AI Mode answer. */
    private fun written(view: View, o: PageOverview, title: String, lines: Int) {
        view.findViewById<TextView>(R.id.found_overview_title).text = title
        view.findViewById<TextView>(R.id.found_overview_text).apply { maxLines = lines; text = Markdown.render(context, o.text) }
        view.findViewById<View>(R.id.found_overview_more).isVisible = false
        view.findViewById<TextView>(R.id.found_overview_note).apply { text = o.note; isVisible = o.note.isNotEmpty() }
        val row = view.findViewById<ViewGroup>(R.id.found_sources)
        (row.parent as View).isVisible = o.sources.isNotEmpty()
        if (row.tag == o.sources) return // an answer that is being written comes here again and again
        row.tag = o.sources
        row.removeAllViews()
        for (s in o.sources.take(MAX_SOURCES)) {
            val card = LayoutInflater.from(context).inflate(R.layout.item_found_source, row, false)
            result(card, s)
            row.addView(card)
        }
    }

    private object Diff : DiffUtil.ItemCallback<ResultRow>() {
        override fun areItemsTheSame(a: ResultRow, b: ResultRow) = when {
            a is ResultRow.Picture && b is ResultRow.Picture -> a.result.url == b.result.url && a.result.title == b.result.title
            a is ResultRow.Link && b is ResultRow.Link -> a.result.url == b.result.url
            a is ResultRow.Overview && b is ResultRow.Overview -> true
            a is ResultRow.Answer && b is ResultRow.Answer -> a.turn == b.turn
            a is ResultRow.Working && b is ResultRow.Working -> true
            a is ResultRow.More && b is ResultRow.More -> true
            else -> a == b
        }
        override fun areContentsTheSame(a: ResultRow, b: ResultRow) = a == b
    }

    private companion object {
        const val FOLDED_LINES = 6
        const val MAX_SOURCES = 12
    }
}
