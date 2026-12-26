package org.quesel.ui.lens

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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
import org.quesel.core.net.Feature
import org.quesel.core.net.PageResults
import org.quesel.core.net.PageTab
import org.quesel.core.net.ResultSite
import org.quesel.runSafely
import org.quesel.ui.LensActivity
import org.quesel.ui.Motion
import org.quesel.ui.Web
import org.quesel.ui.dp

/** Whether search results are shown in the app's own layout. The key is from when only Google's were. */
internal val Prefs.nativeResults: Boolean get() = runSafely { sp.getBoolean("google_native", false) }.getOrDefault(false)

/**
 * Search results in the app's own layout. The sites offer no interface for them and answer only a
 * real browser, so their page loads in the panel's WebView, out of sight behind this view and
 * without its pictures, and [pageReader]'s script reads it: no request more than the page makes,
 * except for the thumbnails shown. Only when the page cannot be read (a question from the site, a
 * changed layout) or the user asks for it, it is shown itself. In Google's AI Mode the panel's
 * search field asks follow-up questions through the page's own field ([googleAskJs]). Main thread.
 */
internal class NativeResults(private val activity: LensActivity, private val panel: PanelController) {
    private val gen = Generation(activity.workRoot)
    private var view: View? = null
    private val list: RecyclerView? get() = view?.findViewById(R.id.found_list)
    private var adapter: ResultsAdapter? = null
    /** What the list shows. */
    private var shown: PageResults? = null
    /** The site whose page is read. */
    private var site: ResultSite? = null
    /** The page is shown because of a question of the site's; once it is answered, the results may follow. */
    private var asked = false
    /** Since when the site shows something else than results, 0: it does not. */
    private var otherAt = 0L
    /** The pages before this one, when the user asked for more results. */
    private var earlier: PageResults? = null
    /** The conversation, while AI Mode is shown. */
    private var chat = ChatProgress(0)
    /** An answer is awaited or being written; the line below the tabs says so wherever the list is scrolled to. */
    private var writing = false
        set(on) {
            field = on
            view?.findViewById<LinearProgressIndicator>(R.id.found_working)?.run { if (on) show() else hide() }
        }
    private var tabbed: List<PageTab> = emptyList()
    /** Whether the search field says it asks AI Mode. */
    private var hinted = false

    /** Whether this view covers the page. */
    val showing: Boolean get() = view?.isVisible == true

    /** The search field asks AI Mode a follow-up question instead of searching. */
    val asking: Boolean get() = showing && shown?.isChat == true

    /**
     * Another search was asked for. The page before it is covered at once: its address may only be
     * known after an upload, and the site's own page is not to be seen in between.
     */
    fun await(kind: ResultKind) {
        hide()
        if (wanted(kind)) cover()
    }

    private fun wanted(kind: ResultKind?) = Prefs.nativeResults && (kind == ResultKind.IMAGE || kind == ResultKind.TEXT)

    /** A page is about to load at [url]: covers it when it is a result page the app can read. */
    fun begin(url: String) {
        if (!wanted(panel.webKind) || ResultSite.of(url) == null) { hide(); return }
        chat = ChatProgress(SystemClock.elapsedRealtime())
        panel.web?.evaluateJavascript(PAGE_OLD, null)
        read(url)
        asked = false
    }

    /** The page moves on by itself or by a tap on it. */
    fun pageStarted(url: String?) {
        if (asked && !showing && url != null && ResultSite.of(url) != null) read(url)
    }

    /** Shows the view, waiting, and reads the page at [url] until it has settled. */
    private fun read(url: String) {
        site = ResultSite.of(url) ?: return
        shown = null; earlier = null; otherAt = 0L
        val v = cover()
        // The fully open panel ends below the screen by as much as it starts below its top.
        list?.run { isVisible = false; updatePadding(bottom = dp(24) + activity.sheet.expandedOffset) }
        // The rows of the page before: animating from them to these, the list can lose its place and stay empty.
        adapter?.renew()
        chat.resume(SystemClock.elapsedRealtime())
        writing = site == ResultSite.GOOGLE && AI_MODE in url
        // AI Mode takes a few seconds before it says anything: its own line tells that it is at work.
        if (writing) { appear(); adapter?.converse(emptyList(), chat::question, ResultRow.Working(R.string.ov_google_thinking)) {} }
        toggle(true)
        syncHint()
        poll(gen.next(), SystemClock.elapsedRealtime(), readyAt = 0)
    }

    /** Puts the view over the page, waiting. */
    private fun cover(): View {
        val v = view ?: activity.layoutInflater.inflate(R.layout.native_results, host(), false).also(::prepare)
        if (v.parent == null) host().addView(v)
        v.isVisible = true
        list?.isVisible = false
        waiting(null)
        pictures(false)
        return v
    }

    /** Whether the page loads its pictures: out of sight they would only cost data. */
    private fun pictures(load: Boolean) { panel.web?.settings?.blockNetworkImage = !load }

    private fun prepare(v: View) {
        view = v
        val made = ResultsAdapter(activity, { panel.webKind?.feature ?: Feature.IMAGE }, onOpen = ::open, onMore = ::more)
        adapter = made
        v.findViewById<RecyclerView>(R.id.found_list).apply {
            val columns = (resources.configuration.screenWidthDp / COLUMN_DP).coerceAtLeast(2)
            layoutManager = StaggeredGridLayoutManager(columns, StaggeredGridLayoutManager.VERTICAL)
            itemAnimator = null // the first pictures arrive with the page: no fade per batch
            adapter = made
        }
        v.findViewById<TabLayout>(R.id.found_tabs).addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) { (tab.tag as? PageTab)?.let(::pick) }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) { list?.smoothScrollToPosition(0) }
        })
    }

    private fun poll(work: Work, startedAt: Long, readyAt: Long) {
        work.postDelayed(if (shown == null || writing) POLL_MS else SETTLE_MS) {
            val web = panel.web ?: return@postDelayed hide()
            val site = site ?: return@postDelayed
            // Anywhere else on the site is a question of its own: a consent page, a check for robots.
            val here = site.isResults(web.url.orEmpty())
            web.evaluateJavascript(pageReader(site)) { json ->
                if (work.isCancelled) return@evaluateJavascript
                App.work.execute {
                    val page = PageResults.parse(json.orEmpty(), site)?.let { if (here) it else it.copy(isResults = false) }
                    App.ui { if (!work.isCancelled) take(page, work, startedAt, readyAt) }
                }
            }
        }
    }

    private fun take(page: PageResults?, work: Work, startedAt: Long, before: Long) {
        val now = SystemClock.elapsedRealtime()
        if (page != null && page.isResults && page.isChat) { converse(page, work, startedAt, now); return }
        if (otherAt != 0L && page?.isResults == true) { otherAt = 0L; if (shown == null && earlier == null) waiting(null) }
        val readyAt = if (before == 0L && page?.ready == true) now else before
        val settled = readyAt > 0 && now - readyAt > SETTLED_MS
        // The first pictures get their thumbnails last: shown without them, the list would jump.
        val complete = page != null && page.results.size >= ENOUGH && (page.pending == 0 || now - startedAt > PENDING_MS)
        if (page != null && page.isResults && (complete || (settled && (page.results.isNotEmpty() || page.overview != null)))) show(page)
        when {
            // The written answer often comes after the results.
            shown != null -> if (!settled && now - startedAt < WRITTEN_MS) poll(work, startedAt, readyAt)
            earlier != null && (settled || now - startedAt > PATIENCE_MS) -> noMore()
            // A question from the site, or a layout this version cannot read: the user gets the page. Many
            // sites go through a page of their own first, which moves on by itself and is not worth showing.
            page?.ready == true && !page.isResults -> {
                if (otherAt == 0L) otherAt = now
                if (now - otherAt > (if (page.checking) CHECK_MS else OTHER_MS)) { val first = !asked; showPage(); asked = first }
                else { if (page.checking) checking(); poll(work, now, readyAt = 0) }
            }
            page != null && readyAt > 0 && now - readyAt > NOTHING_MS && nothingFound(page) -> {
                tabs(page.tabs)
                message(activity.getString(R.string.ov_found_nothing))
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
                ChatProgress.State.WAITING -> ResultRow.Working(R.string.ov_google_thinking)
                ChatProgress.State.WRITING -> ResultRow.Working(R.string.ov_google_writing)
                else -> null
            }) { if (first) list?.toTop() }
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
        adapter?.converse(page.answers, chat::question, ResultRow.Working(R.string.ov_google_thinking)) { list?.run { post(::raiseQuestion) } }
        return true
    }

    /** Brings the last question to the top, with room below it while its answer is still short. */
    private fun raiseQuestion() {
        val list = list ?: return
        val row = adapter?.lastQuestion()?.takeIf { it >= 0 } ?: return
        list.updatePadding(bottom = (list.height - list.dp(QUESTION_DP)).coerceAtLeast(list.dp(24)))
        (list.layoutManager as? StaggeredGridLayoutManager)?.scrollToPositionWithOffset(row, 0)
    }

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

    /** Google answers with a plain "nothing" on its exact matches tab; its other tabs always find something. */
    private fun nothingFound(page: PageResults): Boolean = page.isResults && page.results.isEmpty() &&
        (page.nothing || (site == ResultSite.GOOGLE && page.tabs.any { !it.current } && EXACT in panel.web?.url.orEmpty()))

    private fun show(read: PageResults) {
        // Google can take its answer back a moment after it was there: once shown it stays.
        val page = earlier?.plus(read) ?: read.copy(overview = read.overview ?: shown?.overview)
        // Only new content redraws the list; the page can also lose rows while it loads.
        if (shown?.let { it.overview == page.overview && (it.results.size > page.results.size || it.results == page.results) } == true) return
        writing = false
        val atTop = earlier == null && (shown == null || list?.canScrollVertically(-1) == false)
        shown = page
        tabs(page.tabs)
        appear()
        submit(page, if (page.next.isEmpty()) null else ResultRow.More(page.next)) { list?.run { if (atTop) toTop(); post { revive() } } }
        panel.fitWeb()
    }

    /** In a picture search the pictures come first, in a word search the pages. */
    private fun submit(page: PageResults, end: ResultRow?, done: () -> Unit = {}) =
        adapter?.submit(page, picturesFirst = panel.webKind == ResultKind.IMAGE, end, done)

    /** Loads the results after these, from [url], and adds them to the list. */
    private fun more(url: String) {
        val page = shown ?: return
        val web = panel.web ?: return
        earlier = page
        shown = null
        submit(page, ResultRow.More(""))
        web.evaluateJavascript(PAGE_OLD, null)
        Web.load(web, url) { noMore() }
        poll(gen.next(), SystemClock.elapsedRealtime(), readyAt = 0)
    }

    /** The next page did not come, or has nothing readable: the list stays as it was. */
    private fun noMore() {
        gen.next()
        val page = earlier ?: return
        shown = page
        submit(page, null)
    }

    private fun tabs(tabs: List<PageTab>) {
        val bar = view?.findViewById<TabLayout>(R.id.found_tabs) ?: return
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

    /** A result: from the page when the site's own redirect leads there, as a tap on the page would. */
    private fun open(url: String) {
        val web = panel.web
        if (web != null && site?.isRedirect(url) == true) web.evaluateJavascript("location.href = ${JSONObject.quote(url)}", null)
        else activity.open(url)
    }

    /** The site tests the browser by itself, which takes a while: says so while it lasts. */
    private fun checking() = waiting(activity.getString(R.string.ov_found_checking))

    private fun waiting(text: String?) {
        message(text)
        view?.findViewById<View>(R.id.found_progress)?.isVisible = true
    }

    private fun message(text: String?) {
        val v = view ?: return
        v.findViewById<View>(R.id.found_progress).isVisible = false
        v.findViewById<TextView>(R.id.found_message).apply { isVisible = text != null; this.text = text }
    }

    /** Uncovers the page; the button brings the list back. */
    private fun showPage() {
        gen.next()
        view?.isVisible = false
        pictures(true)
        shown = null; earlier = null; writing = false; asked = false
        syncHint()
        toggle(false)
        panel.fitWeb()
    }

    /** The button next to "open in browser" switches between the list and the site's page. */
    private fun toggle(native: Boolean) = activity.findViewById<MaterialButton>(R.id.web_native).run {
        isVisible = true
        setIconResource(if (native) R.drawable.ic_web else R.drawable.ic_grid)
        contentDescription = activity.getString(if (native) R.string.ov_found_page else R.string.ov_found_list)
        tooltipText = contentDescription
        setOnClickListener { if (native) showPage() else read(panel.web?.url.orEmpty()) }
    }

    /** The page is replaced or closed. */
    fun hide() {
        gen.next()
        shown = null; earlier = null; writing = false; asked = false
        adapter?.clear()
        pictures(true)
        view?.run { isVisible = false; findViewById<View>(R.id.found_tabs).isVisible = false }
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
        /** An answer that is still being written after so long is shown as it was. */
        const val WRITTEN_MS = 30_000L
        /** A loaded page without a single result is not going to get one. */
        const val NOTHING_MS = 1_000L
        const val PENDING_MS = 6_000L
        /** A page on the way to the results moves on within this. */
        const val OTHER_MS = 2_500L
        /** A site's own test of the browser that takes longer than this needs the user. */
        const val CHECK_MS = 90_000L
        /** Fewer results may be a page that is still being written. */
        const val ENOUGH = 4
        const val COLUMN_DP = 200
        /** A short question with the line that waits for its answer. */
        const val QUESTION_DP = 88
        private const val EXACT = "udm=48"
        private const val AI_MODE = "udm=50"
    }
}
