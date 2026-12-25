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
import org.quesel.core.net.LinkResult
import org.quesel.core.net.PageOverview
import org.quesel.core.net.PageResult
import org.quesel.core.net.PageResults
import org.quesel.core.net.PictureResult
import org.quesel.ui.Markdown

/** A row of the list; the layout is its view type. */
internal sealed class GoogleRow(@param:LayoutRes val layout: Int) {
    data class Overview(val overview: PageOverview) : GoogleRow(R.layout.item_google_overview)
    /** An AI Mode answer, by its [turn] in the conversation. */
    data class Answer(val turn: Int, val answer: PageOverview) : GoogleRow(R.layout.item_google_overview)
    data class Question(val text: String) : GoogleRow(R.layout.item_google_question)
    /** AI Mode is at work, and [text] says what it does. */
    data class Working(@param:StringRes val text: Int) : GoogleRow(R.layout.item_google_working)
    data class Heading(val text: Int) : GoogleRow(R.layout.item_google_heading)
    data class Picture(val result: PictureResult) : GoogleRow(R.layout.item_google_picture)
    data class Link(val result: LinkResult) : GoogleRow(R.layout.item_google_link)
}

/** The list of [GoogleResults]: the AI Overview, the pictures in columns, then the web results; or an AI Mode conversation. */
internal class GoogleResultsAdapter(private val context: Context, private val onOpen: (String) -> Unit) :
    ListAdapter<GoogleRow, GoogleResultsAdapter.Holder>(Diff) {
    private val pictures = ResultPictures(context)
    /** The overview is folded to a few lines until the user wants all of it. */
    private var unfolded = false
    /** The overview comes into a list that is already there, and grows into it. */
    private var arriving = false
    private var list: RecyclerView? = null

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) { list = recyclerView }
    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) { list = null }

    class Holder(view: View) : RecyclerView.ViewHolder(view)

    fun submit(page: PageResults, done: () -> Unit) {
        val rows = ArrayList<GoogleRow>()
        page.overview?.let { rows += GoogleRow.Overview(it) }
        arriving = page.overview != null && currentList.isNotEmpty() && currentList.none { it is GoogleRow.Overview }
        // Google mixes a few web results into the pictures: here each kind has its own part.
        val (images, links) = page.results.partition { it is PictureResult }
        // Alone on the page, the pictures already have the tab's name above them.
        if (images.isNotEmpty() && rows.size + links.size > 0) rows += GoogleRow.Heading(R.string.ov_google_pictures)
        images.filterIsInstance<PictureResult>().mapTo(rows) { GoogleRow.Picture(it) }
        if (links.isNotEmpty()) rows += GoogleRow.Heading(R.string.ov_google_links)
        links.filterIsInstance<LinkResult>().mapTo(rows) { GoogleRow.Link(it) }
        submitList(rows, done)
    }

    /** Shows a conversation's [answers]; [question] has the user's words, [working] says that the last answer is not complete. */
    fun converse(answers: List<PageOverview>, question: (Int) -> String?, working: GoogleRow.Working?, done: () -> Unit) {
        val rows = ArrayList<GoogleRow>()
        answers.forEachIndexed { turn, answer ->
            // The page's own heading for a turn that was not asked here.
            (question(turn) ?: answer.title.takeIf { turn > 0 })?.let { rows += GoogleRow.Question(it) }
            if (answer.text.isNotEmpty()) rows += GoogleRow.Answer(turn, answer)
        }
        if (working != null) {
            question(answers.size)?.let { rows += GoogleRow.Question(it) } // the page has not taken it up yet
            rows += working
        }
        submitList(rows, done)
    }

    /** Where the last question is, to bring it into view. */
    fun lastQuestion(): Int = currentList.indexOfLast { it is GoogleRow.Question }

    /** Another page is coming: nothing of this one stays, except for pictures both may show. */
    fun renew() { unfolded = false; arriving = false; submitList(null) }

    fun clear() { renew(); pictures.clear() }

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
            is GoogleRow.Overview -> {
                // A row that is on screen keeps its height for a moment; one from the pool has none to keep.
                val from = if (arriving) 0 else view.height.takeIf { view.isAttachedToWindow && it > 0 }
                arriving = false
                overview(view, row.overview)
                if (from != null) view.growRow(from, rowWidth(view))
            }
            is GoogleRow.Answer -> written(view, row.answer, context.getString(R.string.ov_google_ai_mode), Int.MAX_VALUE)
            is GoogleRow.Question -> view.findViewById<TextView>(R.id.google_question).text = row.text
            is GoogleRow.Working -> view.findViewById<TextView>(R.id.google_working_text).setText(row.text)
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

    override fun onViewAttachedToWindow(holder: Holder) { if (holder.itemViewType == R.layout.item_google_working) holder.itemView.pulse(true) }
    override fun onViewDetachedFromWindow(holder: Holder) { if (holder.itemViewType == R.layout.item_google_working) holder.itemView.pulse(false) }

    private fun result(view: View, r: PageResult) {
        view.findViewById<TextView>(R.id.google_title).text = r.title
        view.findViewById<TextView>(R.id.google_site).text = r.site.ifEmpty { r.url.toUri().host.orEmpty() }
        view.findViewById<TextView>(R.id.google_extra)?.apply { text = r.extra; isVisible = r.extra.isNotEmpty() }
        icon(view.findViewById(R.id.google_icon), r.icon)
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
        val text = view.findViewById<TextView>(R.id.google_overview_text)
        val more = view.findViewById<MaterialButton>(R.id.google_overview_more)
        more.setText(if (unfolded) R.string.ov_google_less else R.string.ov_google_more)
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
        view.findViewById<TextView>(R.id.google_overview_title).text = title
        view.findViewById<TextView>(R.id.google_overview_text).apply { maxLines = lines; text = Markdown.render(context, o.text) }
        view.findViewById<View>(R.id.google_overview_more).isVisible = false
        view.findViewById<TextView>(R.id.google_overview_note).apply { text = o.note; isVisible = o.note.isNotEmpty() }
        val row = view.findViewById<ViewGroup>(R.id.google_sources)
        (row.parent as View).isVisible = o.sources.isNotEmpty()
        if (row.tag == o.sources) return // an answer that is being written comes here again and again
        row.tag = o.sources
        row.removeAllViews()
        for (s in o.sources.take(MAX_SOURCES)) {
            val card = LayoutInflater.from(context).inflate(R.layout.item_google_source, row, false)
            result(card, s)
            row.addView(card)
        }
    }

    private object Diff : DiffUtil.ItemCallback<GoogleRow>() {
        override fun areItemsTheSame(a: GoogleRow, b: GoogleRow) = when {
            a is GoogleRow.Picture && b is GoogleRow.Picture -> a.result.url == b.result.url && a.result.title == b.result.title
            a is GoogleRow.Link && b is GoogleRow.Link -> a.result.url == b.result.url
            a is GoogleRow.Overview && b is GoogleRow.Overview -> true
            a is GoogleRow.Answer && b is GoogleRow.Answer -> a.turn == b.turn
            a is GoogleRow.Working && b is GoogleRow.Working -> true
            else -> a == b
        }
        override fun areContentsTheSame(a: GoogleRow, b: GoogleRow) = a == b
    }

    private companion object {
        const val FOLDED_LINES = 6
        const val MAX_SOURCES = 12
    }
}
