package org.quesel.ui.lens

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.tabs.TabLayout
import org.json.JSONObject
import org.quesel.App
import org.quesel.Generation
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Work
import org.quesel.core.net.ChatProgress
import org.quesel.core.net.PageResults
import org.quesel.core.net.PageTab
import org.quesel.core.net.ProviderUrls
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion
import org.quesel.ui.Web
import org.quesel.ui.dp

/** Whether Google's picture results are shown in the app's own layout. */
internal val Prefs.nativeGoogle: Boolean get() = runSafely { sp.getBoolean("google_native", false) }.getOrDefault(false)

/**
 * Google's picture results in the app's own layout. Google offers no interface for them, so its
 * page loads in the panel's WebView as always, behind this view, and [GOOGLE_PAGE_JS] reads it:
 * no request more than the page makes, except for thumbnails the page has not loaded yet. When the
 * page cannot be read (a question from Google, a changed layout), it is shown itself. In AI Mode the
 * panel's search field asks follow-up questions through the page's own field ([googleAskJs]). Main thread.
 */
internal class GoogleResults(private val activity: LensActivity, private val panel: PanelController) {
    private val gen = Generation(activity.workRoot)
    private var view: View? = null
    private val list: RecyclerView? get() = view?.findViewById(R.id.google_list)
    private var adapter: GoogleResultsAdapter? = null
    /** What the list shows. */
    private var shown: PageResults? = null
    /** The conversation, while AI Mode is shown. */
    private var chat = ChatProgress(0)
    /** An answer is awaited or being written; the line below the tabs says so wherever the list is scrolled to. */
    private var writing = false
        set(on) {
            field = on
            view?.findViewById<LinearProgressIndicator>(R.id.google_working)?.run { if (on) show() else hide() }
        }
    private var tabbed: List<PageTab> = emptyList()
    /** Whether the search field says it asks AI Mode. */
    private var hinted = false

    /** Whether this view covers the page. */
    val showing: Boolean get() = view?.isVisible == true

    /** The search field asks AI Mode a follow-up question instead of searching. */
    val asking: Boolean get() = showing && shown?.isChat == true

    /** A page is about to load at [url]: covers it when it is one of Google's result pages. */
    fun begin(url: String) {
        if (!Prefs.nativeGoogle || panel.webKind != ResultKind.IMAGE) { hide(); return }
        if (!readable(url)) { hide(); return }
        chat = ChatProgress(SystemClock.elapsedRealtime())
        panel.web?.evaluateJavascript(GOOGLE_PAGE_OLD, null)
        read(url)
    }

    /** Shows the view, waiting, and reads the page at [url] until it has settled. */
    private fun read(url: String) {
        shown = null
        val v = view ?: activity.layoutInflater.inflate(R.layout.google_results, host(), false).also(::prepare)
        if (v.parent == null) host().addView(v)
        v.isVisible = true
        list?.run { isVisible = false; updatePadding(bottom = dp(24)) }
        // The rows of the page before: animating from them to these, the list can lose its place and stay empty.
        adapter?.renew()
        message(null)
        chat.resume(SystemClock.elapsedRealtime())
        writing = AI_MODE in url
        // AI Mode takes a few seconds before it says anything: its own line tells that it is at work.
        if (writing) { appear(); adapter?.converse(emptyList(), chat::question, GoogleRow.Working(R.string.ov_google_thinking)) {} }
        else v.findViewById<View>(R.id.google_progress).isVisible = true
        toggle(true)
        syncHint()
        poll(gen.next(), SystemClock.elapsedRealtime(), readyAt = 0)
    }

    private fun prepare(v: View) {
        view = v
        val made = GoogleResultsAdapter(activity, onOpen = ::open)
        adapter = made
        v.findViewById<RecyclerView>(R.id.google_list).apply {
            val columns = (resources.configuration.screenWidthDp / COLUMN_DP).coerceAtLeast(2)
            layoutManager = StaggeredGridLayoutManager(columns, StaggeredGridLayoutManager.VERTICAL)
            itemAnimator = null // the first pictures arrive with the page: no fade per batch
            adapter = made
        }
        v.findViewById<TabLayout>(R.id.google_tabs).addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { (tab.tag as? PageTab)?.let(::pick) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) { list?.smoothScrollToPosition(0) }
        })
    }

    private fun poll(work: Work, startedAt: Long, readyAt: Long) {
        work.postDelayed(if (shown == null || writing) POLL_MS else SETTLE_MS) {
            val web = panel.web ?: return@postDelayed hide()
            web.evaluateJavascript(GOOGLE_PAGE_JS) { json ->
                if (work.isCancelled) return@evaluateJavascript
                App.work.execute {
                    val page = PageResults.parse(json.orEmpty())
                    App.ui { if (!work.isCancelled) take(page, work, startedAt, readyAt) }
                }
            }
        }
    }

    private fun take(page: PageResults?, work: Work, startedAt: Long, before: Long) {
        val now = SystemClock.elapsedRealtime()
        if (page != null && page.isResults && page.isChat) { converse(page, work, startedAt, now); return }
        val readyAt = if (before == 0L && page?.ready == true) now else before
        val settled = readyAt > 0 && now - readyAt > SETTLED_MS
        // The first pictures get their thumbnails last: shown without them, the list would jump.
        val complete = page != null && page.results.size >= ENOUGH && (page.pending == 0 || now - startedAt > PENDING_MS)
        if (page != null && page.isResults && (complete || (settled && (page.results.isNotEmpty() || page.overview != null)))) show(page)
        when {
            shown != null -> if (!settled) poll(work, startedAt, readyAt) // the AI Overview is often written after the pictures
            // A question from Google, or a layout this version cannot read: the user gets the page.
            page?.ready == true && !page.isResults -> showPage()
            page != null && readyAt > 0 && now - readyAt > NOTHING_MS && nothingFound(page) -> {
                tabs(page.tabs)
                message(activity.getString(R.string.ov_google_nothing))
            }
            settled || now - startedAt > PATIENCE_MS -> showPage()
            else -> poll(work, startedAt, readyAt)
        }
    }

    /** AI Mode: the answers so far, and more of them until the last one is complete. */
    private fun converse(page: PageResults, work: Work, startedAt: Long, now: Long) {
        val state = chat.step(page.answers, now)
        if (state == ChatProgress.State.LOST) { showPage(); return }
        writing = state != ChatProgress.State.DONE
        if (page.answers.any { it.text.isNotEmpty() }) {
            tabs(page.tabs)
            appear()
            val first = shown == null // the line that says "thinking" would otherwise keep its place, below the answer
            shown = page
            syncHint()
            panel.fitWeb()
            adapter?.converse(page.answers, chat::question, when (state) {
                ChatProgress.State.WAITING -> GoogleRow.Working(R.string.ov_google_thinking)
                ChatProgress.State.WRITING -> GoogleRow.Working(R.string.ov_google_writing)
                else -> null
            }) { if (first) toTop() }
        }
        if (writing) poll(work, startedAt, readyAt = 0)
    }

    /** Puts [question] to AI Mode; false when it is not shown. */
    fun ask(question: String): Boolean {
        val page = shown?.takeIf { asking } ?: return false
        val web = panel.web ?: return false
        if (question.isBlank() || writing) return true // the words stay in the field until the answer is complete
        val now = SystemClock.elapsedRealtime()
        writing = true
        chat.ask(question, now)
        activity.queryField.run { text = null; clearFocus() }
        panel.show(BottomSheetBehavior.STATE_EXPANDED)
        val work = gen.next()
        web.evaluateJavascript(googleAskJs(JSONObject.quote(question))) { asked ->
            if (work.isCancelled) return@evaluateJavascript
            if (asked == "true") poll(work, now, readyAt = 0)
            else { activity.queryField.setText(question); showPage() } // nothing to ask in, or a question of Google's own first: the page shows it
        }
        // Posted: opening the panel gives the list its full height with the next layout.
        adapter?.converse(page.answers, chat::question, GoogleRow.Working(R.string.ov_google_thinking)) { list?.run { post(::raiseQuestion) } }
        return true
    }

    /** Brings the last question to the top, with room below it while its answer is still short. */
    private fun raiseQuestion() {
        val list = list ?: return
        val row = adapter?.lastQuestion()?.takeIf { it >= 0 } ?: return
        list.updatePadding(bottom = (list.height - list.dp(QUESTION_DP)).coerceAtLeast(list.dp(24)))
        (list.layoutManager as? StaggeredGridLayoutManager)?.scrollToPositionWithOffset(row, 0)
    }

    /** With an offset: without one, the layout can place a row it already had outside the list, and all others after it. */
    private fun toTop() { (list?.layoutManager as? StaggeredGridLayoutManager)?.scrollToPositionWithOffset(0, 0) }

    /** The search field says what it does; its text depends on whether AI Mode is shown. */
    private fun syncHint() {
        if (asking == hinted) return
        hinted = asking
        activity.syncSearchHint()
    }

    /** The list takes the place of the progress circle. */
    private fun appear() {
        message(null)
        val list = list ?: return
        if (list.isVisible) return
        list.isVisible = true
        if (Prefs.animations) list.apply { alpha = 0f; animate().alpha(1f).setDuration(Motion.medium2(activity).toLong()).start() }
    }

    /** Google answers with a plain "nothing" on its exact matches tab; the other tabs always find something. */
    private fun nothingFound(page: PageResults): Boolean =
        page.isResults && page.results.isEmpty() && page.tabs.any { !it.current } && EXACT in panel.web?.url.orEmpty()

    private fun show(page: PageResults) {
        // Only new content redraws the list; the page can also lose rows while it loads.
        if (shown?.let { it.overview == page.overview && it.results.size >= page.results.size } == true) return
        writing = false
        val atTop = shown == null || list?.canScrollVertically(-1) == false
        shown = page
        tabs(page.tabs)
        appear()
        adapter?.submit(page) { if (atTop) toTop() }
        panel.fitWeb()
    }

    private fun tabs(tabs: List<PageTab>) {
        val bar = view?.findViewById<TabLayout>(R.id.google_tabs) ?: return
        bar.isVisible = tabs.size > 1
        if (tabs == tabbed) return
        tabbed = tabs
        bar.removeAllTabs()
        // The current tab carries no [PageTab], so only the user's taps reach [pick].
        for (t in tabs) bar.addTab(bar.newTab().setText(t.label).setTag(t.takeIf { !it.current }), false)
        tabs.indexOfFirst { it.current }.takeIf { it >= 0 }?.let { bar.getTabAt(it)?.select() }
    }

    /** Another tab of the same search: the page goes there, and is read again. */
    private fun pick(tab: PageTab) {
        tabbed = emptyList() // the user's pick is marked before the page confirms it
        panel.loadWeb(tab.url)
    }

    /** A result: through the page when Google's own redirect leads there, as a tap on the page would. */
    private fun open(url: String) {
        val web = panel.web
        if (web != null && ProviderUrls.isGoogleResult(url)) Web.load(web, url) { e -> activity.notify(e.message.orEmpty()) }
        else activity.open(url)
    }

    private fun message(text: String?) {
        val v = view ?: return
        v.findViewById<View>(R.id.google_progress).isVisible = false
        v.findViewById<TextView>(R.id.google_message).apply { isVisible = text != null; this.text = text }
    }

    /** Uncovers the page; the button brings the list back. */
    private fun showPage() {
        gen.next()
        view?.isVisible = false
        shown = null; writing = false
        syncHint()
        toggle(false)
        panel.fitWeb()
    }

    /** The button next to "open in browser" switches between the list and Google's page. */
    private fun toggle(native: Boolean) = activity.findViewById<MaterialButton>(R.id.web_native).run {
        isVisible = true
        setIconResource(if (native) R.drawable.ic_web else R.drawable.ic_grid)
        contentDescription = activity.getString(if (native) R.string.ov_google_page else R.string.ov_google_list)
        tooltipText = contentDescription
        setOnClickListener { if (native) showPage() else read(panel.web?.url.orEmpty()) }
    }

    /** The page is replaced or closed. */
    fun hide() {
        gen.next()
        shown = null; writing = false
        adapter?.clear()
        view?.run { isVisible = false; findViewById<View>(R.id.google_tabs).isVisible = false }
        if (activity.sheetReady) { activity.findViewById<View>(R.id.web_native).isVisible = false; syncHint() }
    }

    fun release() { hinted = false; hide(); adapter = null; view = null }

    private fun host(): ViewGroup = activity.findViewById(R.id.web_host)

    private companion object {
        const val POLL_MS = 300L
        /** Between reads once something is shown. */
        const val SETTLE_MS = 1_200L
        /** After the page finished loading, what comes late has come. */
        const val SETTLED_MS = 5_000L
        /** A page that shows nothing readable for so long is shown itself. */
        const val PATIENCE_MS = 15_000L
        /** A loaded page without a single result is not going to get one. */
        const val NOTHING_MS = 1_000L
        const val PENDING_MS = 6_000L
        /** Fewer results may be a page that is still being written. */
        const val ENOUGH = 4
        const val COLUMN_DP = 200
        /** A short question with the line that waits for its answer. */
        const val QUESTION_DP = 88
        private const val EXACT = "udm=48"
        private const val AI_MODE = "udm=50"

        fun readable(url: String): Boolean = ProviderUrls.isGoogleResult(url) &&
            url.toUri().run { path == "/search" && !ProviderUrls.isGoogleConsent(host.orEmpty()) }
    }
}
