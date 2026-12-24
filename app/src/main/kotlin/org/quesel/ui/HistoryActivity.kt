package org.quesel.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryFit
import org.quesel.core.net.TextSearch
import org.quesel.core.history.HistoryLog
import org.quesel.core.history.newestFirst
import org.quesel.core.net.Feature
import org.quesel.history.HistoryStore
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.runSafely
import org.quesel.ui.lens.webBrowserIntent

/**
 * The local search history: entries grouped by day, with the same actions the overlay offers.
 * Tapping an entry opens its result page (in the app's locked-down WebView or the browser, per
 * the settings) or copies a translation; long-pressing deletes one, and so does a swipe, which can
 * be undone. The list is a plain [RecyclerView]; nothing here touches the network except a result
 * page the user opens.
 */
class HistoryActivity : AppCompatActivity() {
    private lateinit var list: RecyclerView
    private lateinit var empty: android.widget.TextView
    private lateinit var webPanel: View
    private lateinit var webHost: ViewGroup
    private lateinit var webTitle: android.widget.TextView
    private lateinit var backCallback: OnBackPressedCallback
    private val adapter = HistoryAdapter(
        onOpen = ::openEntry,
        onDelete = ::confirmDelete,
        isAlive = { !isDestroyed },
    )
    private var all: List<HistoryEntry> = emptyList()
    /** Lowercase search fields per entry, built off the UI thread with [all]. */
    private var haystacks: List<String> = emptyList()
    private var loadGen = 0
    private var query = ""
    /** Filter work belongs to the query generation that started it; a newer query bumps this. */
    private var filterGen = 0
    private val startFilter = Runnable { filterNow() }
    private var web: android.webkit.WebView? = null
    private var searchItem: MenuItem? = null
    /** Swiped entries, hidden from the list; deleted when their Undo snackbar goes. */
    private val deleting = LinkedHashSet<Long>()

    override fun attachBaseContext(newBase: android.content.Context) {
        Theming.prepare() // before the AppCompat delegate reads the day/night mode
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Quesel)
        Theming.apply(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.history)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = b.left, right = b.right, top = b.top, bottom = b.bottom)
            insets
        }
        list = findViewById(R.id.history_list)
        empty = findViewById(R.id.history_empty)
        webPanel = findViewById(R.id.web_panel)
        webHost = findViewById(R.id.web_host)
        webTitle = findViewById(R.id.web_title)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT) {
            override fun getMovementFlags(r: RecyclerView, vh: RecyclerView.ViewHolder): Int =
                if (adapter.rowAt(vh.bindingAdapterPosition) is HistoryRow.Day) 0
                else super.getMovementFlags(r, vh)
            override fun onMove(r: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val position = vh.bindingAdapterPosition
                val entry = (adapter.rowAt(position) as? HistoryRow.Item)?.entry
                if (entry == null) { if (position >= 0) adapter.notifyItemChanged(position); return }
                swipedAway(entry)
            }
        }).attachToRecyclerView(list)
        findViewById<View>(R.id.web_close).setOnClickListener { closeWeb() }
        findViewById<View>(R.id.web_browser).setOnClickListener { web?.url?.let { openBrowser(it) } }
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                if (searchItem?.isActionViewExpanded == true) searchItem?.collapseActionView()
                else closeWeb()
            }
        }
        onBackPressedDispatcher.addCallback(this, backCallback)
    }

    override fun onResume() {
        super.onResume()
        HistoryStore.prune()
        reload()
    }

    // Hidden: the decrypted rows and thumbnails go with the store's copy; onResume reads them again.
    override fun onStop() {
        super.onStop()
        deleting.toList().forEach(::deleteNow) // leaving the screen is the end of the undo
        forget(); HistoryStore.release()
    }

    /** Drops the shown entries, their search fields, pending loads and filters, and the thumbnails. */
    private fun forget() {
        loadGen++
        filterGen++
        list.removeCallbacks(startFilter)
        all = emptyList()
        haystacks = emptyList()
        adapter.forget()
    }

    override fun onDestroy() {
        super.onDestroy()
        list.removeCallbacks(startFilter)
        adapter.evictThumbnails()
        releaseWeb(web)
        web = null
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.history, menu)
        val item = menu.findItem(R.id.search)
        searchItem = item
        (item.actionView as SearchView).apply {
            queryHint = getString(R.string.set_search_history)
            maxWidth = Int.MAX_VALUE
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true.also { clearFocus() }
                override fun onQueryTextChange(q: String): Boolean { this@HistoryActivity.query = q; refresh(debounce = true); return true }
            })
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem): Boolean { backCallback.isEnabled = true; return true }
            override fun onMenuItemActionCollapse(i: MenuItem): Boolean {
                this@HistoryActivity.query = ""
                refresh()
                backCallback.isEnabled = webPanel.visibility == View.VISIBLE
                return true
            }
        })
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> { finish(); true }
        R.id.history_clear -> { confirmClear(); true }
        R.id.history_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("open", "history")); true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun reload() {
        // Hidden state stays empty; a late delete/clear callback must not load while stopped.
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val my = ++loadGen
        HistoryStore.entries { list ->
            if (isDestroyed) return@entries
            // Sorting and the lowercase search fields are the heavy part: keep them off the UI thread.
            App.work.execute {
                val sorted = list.newestFirst()
                val hay = sorted.map(HistoryLog::haystack)
                App.ui { if (!isDestroyed && my == loadGen) { all = sorted; haystacks = hay; refresh() } }
            }
        }
    }

    private fun refresh(debounce: Boolean = false) {
        filterGen++
        list.removeCallbacks(startFilter)
        // Typing: one pass after the pause, not one per keystroke; a reload applies at once.
        if (debounce) list.postDelayed(startFilter, 150) else filterNow()
    }

    /** Filters on [App.work] with the snapshot the query was made with; a newer query drops the result. */
    private fun filterNow() {
        val my = filterGen
        val entries = all
        val hay = haystacks
        val q = query
        App.work.execute {
            val found = HistoryLog.filter(entries, hay, q)
            App.ui { if (!isDestroyed && my == filterGen) showRows(found, q) }
        }
    }

    /** Builds the day headings on the UI thread, where the date labels' strings are resolved. */
    private fun showRows(matches: List<HistoryEntry>, q: String) {
        val found = if (deleting.isEmpty()) matches else matches.filterNot { it.id in deleting }
        val rows = ArrayList<HistoryRow>(found.size + 8)
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        // One formatter for the screen: a day label is built for every day heading.
        val dates = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        var day: LocalDate? = null
        for (entry in found) {
            val date = Instant.ofEpochMilli(entry.time).atZone(zone).toLocalDate()
            if (date != day) { day = date; rows += HistoryRow.Day(dayLabel(date, today, dates)) }
            rows += HistoryRow.Item(entry)
        }
        adapter.submit(rows)
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (all.all { it.id in deleting }) getString(R.string.set_history_empty)
            else getString(R.string.set_history_no_match, q)
    }

    private fun dayLabel(date: LocalDate, today: LocalDate, dates: DateTimeFormatter): String = when (date) {
        today -> getString(R.string.set_today)
        today.minusDays(1) -> getString(R.string.set_yesterday)
        else -> date.format(dates)
    }

    private fun openEntry(entry: HistoryEntry) {
        // A shortened entry is incomplete: nothing is opened or started from it (a cut code could
        // dial or open something else), it is only copied, as its label says.
        if (entry.shortened) {
            if (entry.text.isEmpty()) { snack(getString(R.string.set_nothing_to_open)); return }
            copyText(entry.text)
            snack(getString(R.string.set_history_shortened_copied))
            return
        }
        // An address too long to keep is built again from the whole query.
        val url = entry.url.ifEmpty { rebuiltUrl(entry).orEmpty() }
        val uri = Uri.parse(url)
        // Uri keeps the scheme as written: an imported "HTTPS://" entry is a web address too.
        val scheme = uri.scheme?.lowercase()
        val isWeb = scheme == "https" || (scheme == "http" && Net.isLocalHost(uri.host.orEmpty()))
        // A scanned web link or a song's page: other sites belong in the browser.
        if ((entry.kind == HistoryKind.CODE || entry.kind == HistoryKind.SOUND) && url.isNotEmpty() && isWeb) { openBrowser(url); return }
        if (entry.kind == HistoryKind.CODE) {
            // The same action the overlay's QR card offers (dial, mail, maps, messaging); a code
            // with any other scheme has none, so it is copied and the user is told.
            val action = EntityFinder.forCode(entry.text.ifBlank { url }).firstOrNull()
            if (action != null && runSafely {
                    startActivity(action.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess) return
            if (entry.text.isEmpty()) { snack(getString(R.string.set_nothing_to_open)); return }
            copyText(entry.text)
            snack(getString(R.string.set_code_copied))
            return
        }
        if (url.isNotEmpty() && isWeb) {
            // Opening a saved result asks the provider again: the same network rules apply as
            // when it was first searched.
            val feature = featureOf(entry.kind)
            if (!Net.allowed(feature)) { snack(if (Prefs.offline) getString(R.string.set_offline_on) else getString(R.string.set_network_feature_off, feature.key)); return }
            webFeature = feature
            if (!Prefs.resultsInBrowser) showWeb(url)
            else if (!Web.customTab(this, url, if (Prefs.resultsFull) 0 else (resources.displayMetrics.heightPixels * 0.6f).toInt())) snack(getString(R.string.set_no_browser_page))
        } else {
            if (entry.text.isEmpty()) { snack(getString(R.string.set_nothing_to_open)); return }
            copyText(entry.text)
            if (android.os.Build.VERSION.SDK_INT < 33) snack(getString(R.string.set_copied))
        }
    }

    private fun rebuiltUrl(entry: HistoryEntry): String? = when {
        !HistoryFit.rebuildable(entry.kind, entry.provider) || entry.text.isEmpty() -> null
        // The built-in provider's own page, never the configured search's fallback.
        entry.kind == HistoryKind.TEXT -> TextSearch.builtIn(entry.provider, entry.text)
        else -> Engines.translateWebUrl(entry.text, entry.to.ifEmpty { Prefs.targetLang })
    }

    /**
     * The network feature of the result shown in the panel, checked on every page request (from
     * WebView threads). Null while no page is shown, which blocks the hidden view's requests.
     */
    @Volatile private var webFeature: Feature? = null

    private fun featureOf(kind: HistoryKind) = when (kind) {
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> Feature.IMAGE
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> Feature.TRANSLATE
        HistoryKind.AI -> Feature.AI
        HistoryKind.TEXT -> Feature.SEARCH
        HistoryKind.SOUND -> Feature.SOUND
        HistoryKind.CODE -> Feature.SEARCH // opening a code can load a search page
    }

    private fun showWeb(url: String) {
        // Only pages the network rules allow: an old entry can point anywhere.
        if (!Net.isAllowedPageUrl(url)) { snack(getString(R.string.set_result_not_allowed)); return }
        if (web == null) {
            web = Web.create(this, feature = { webFeature }, onExternal = { openBrowser(it.toString()) }, onPage = { _ -> },
                onGone = { gone -> if (web === gone) { web = null; closeWeb(); snack(getString(R.string.set_page_gone)) } },
                pageColor = { if (Prefs.pageTheme) webHost.themeColor(com.google.android.material.R.attr.colorSurfaceContainerLow) else null }).also {
                webHost.addView(it, ViewGroup.LayoutParams(-1, -1))
            }
        }
        webTitle.text = Uri.parse(url).host ?: getString(R.string.set_results)
        webPanel.visibility = View.VISIBLE
        backCallback.isEnabled = true
        web?.let { Web.load(it, url) { e -> closeWeb(); snack(e.message.orEmpty()) } }
    }

    private fun closeWeb() {
        webPanel.visibility = View.GONE
        webFeature = null
        web?.let(Web::blank)
        backCallback.isEnabled = searchItem?.isActionViewExpanded == true
    }

    private fun openBrowser(url: String) {
        // Only web addresses: a saved or scanned value may carry any scheme, and those must not
        // fire another app's intent from the history.
        val i = webBrowserIntent(url) ?: return
        runSafely { startActivity(i) }.onFailure { snack(getString(R.string.set_no_browser)) }
    }

    /** A swipe is easily made by accident, so it can be undone until its snackbar goes. */
    private fun swipedAway(entry: HistoryEntry) {
        deleting += entry.id
        refresh()
        Snackbar.make(findViewById(R.id.root), R.string.set_deleted, Snackbar.LENGTH_LONG)
            .setAction(R.string.set_undo) { deleting -= entry.id; refresh() }
            .addCallback(object : Snackbar.Callback() {
                override fun onDismissed(bar: Snackbar?, event: Int) {
                    if (event != DISMISS_EVENT_ACTION) deleteNow(entry.id)
                }
            }).show()
    }

    private fun deleteNow(id: Long) {
        if (id !in deleting) return
        HistoryStore.delete(id) { ok ->
            deleting -= id
            if (isDestroyed) return@delete
            reload(); if (!ok) snack(getString(R.string.set_could_not_delete))
        }
    }

    private fun confirmDelete(entry: HistoryEntry) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.set_delete_entry)
            .setPositiveButton(R.string.set_delete) { _, _ -> HistoryStore.delete(entry.id) { ok ->
                if (!isDestroyed) { reload(); if (!ok) snack(getString(R.string.set_could_not_delete)) }
            } }
            .setNegativeButton(R.string.set_cancel, null).show()
    }

    private fun confirmClear() {
        if (all.isEmpty()) { snack(getString(R.string.set_history_empty_short)); return }
        MaterialAlertDialogBuilder(this).setTitle(R.string.set_clear_history_question)
            .setMessage(R.string.set_clear_history_message)
            .setPositiveButton(R.string.set_clear) { _, _ -> forget(); HistoryStore.clear { ok ->
                if (!isDestroyed) { reload(); snack(if (ok) getString(R.string.set_history_cleared) else getString(R.string.set_could_not_clear)) }
            } }
            .setNegativeButton(R.string.set_cancel, null).show()
    }

    private fun snack(s: String) {
        if (isFinishing || isDestroyed) return // back was pressed: no snack on a closing screen
        Snackbar.make(findViewById(R.id.root), s, snackTime(s)).show()
    }
}
