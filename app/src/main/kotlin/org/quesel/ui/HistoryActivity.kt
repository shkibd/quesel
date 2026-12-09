package org.quesel.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.history.HistoryEntry
import org.quesel.core.history.HistoryKind
import org.quesel.core.history.HistoryLog
import org.quesel.history.HistoryStore
import org.quesel.net.Engines
import org.quesel.net.Net
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The local search history: entries grouped by day, with the same actions the overlay offers.
 * Tapping an entry opens its result page (in the app's locked-down WebView or the browser, per
 * the settings) or copies a translation; long-pressing or swiping deletes one. The list is a
 * plain [RecyclerView]; nothing here touches the network except a result page the user opens.
 */
class HistoryActivity : AppCompatActivity() {
    private sealed class Row {
        class Day(val label: String) : Row()
        class Item(val entry: HistoryEntry) : Row()
    }

    private class RowHolder(view: View, val icon: ImageView, val title: TextView, val meta: TextView, val thumb: ImageView) :
        RecyclerView.ViewHolder(view)

    private class DayHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var webPanel: View
    private lateinit var webHost: ViewGroup
    private lateinit var webTitle: TextView
    private val adapter = Adapter()
    private val rows = ArrayList<Row>()
    private var all: List<HistoryEntry> = emptyList()
    /** Lowercase search fields per entry, built off the UI thread with [all]. */
    private var haystacks: List<String> = emptyList(); private var loadGen = 0
    /** Decoded thumbnails: ~100 KB each at most, so scrolls do not decode the files again. */
    private val thumbs = object : android.util.LruCache<Long, android.graphics.Bitmap>(4 shl 20) { override fun sizeOf(key: Long, value: android.graphics.Bitmap) = value.byteCount }
    private var query = ""
    private var web: android.webkit.WebView? = null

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
                if (vh is DayHolder) 0 else super.getMovementFlags(r, vh)
            override fun onMove(r: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder) = false
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val position = vh.bindingAdapterPosition
                val entry = (rows.getOrNull(position) as? Row.Item)?.entry
                if (entry == null) { if (position >= 0) adapter.notifyItemChanged(position); return }
                HistoryStore.delete(entry.id) { ok -> reload(); toast(if (ok) "Deleted" else "Could not delete") }
            }
        }).attachToRecyclerView(list)
        findViewById<View>(R.id.web_close).setOnClickListener { closeWeb() }
        findViewById<View>(R.id.web_browser).setOnClickListener { web?.url?.let { openBrowser(it) } }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webPanel.visibility == View.VISIBLE) closeWeb() else finish()
            }
        })
    }
    override fun onResume() {
        super.onResume()
        HistoryStore.prune()
        reload()
    }
    override fun onStop() { super.onStop(); HistoryStore.release() }

    override fun onDestroy() {
        super.onDestroy()
        thumbs.evictAll()
        web?.let { Web.release(it); it.stopLoading(); (it.parent as? ViewGroup)?.removeView(it); if (!Prefs.webKeepCookies) it.clearCache(true); it.destroy() }
        web = null
        if (!Prefs.webKeepCookies) runCatching { Web.clearData() }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.history, menu)
        val item = menu.findItem(R.id.search)
        (item.actionView as SearchView).apply {
            queryHint = "Search history"
            maxWidth = Int.MAX_VALUE
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true.also { clearFocus() }
                override fun onQueryTextChange(q: String): Boolean { this@HistoryActivity.query = q; refresh(); return true }
            })
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem) = true
            override fun onMenuItemActionCollapse(i: MenuItem): Boolean { this@HistoryActivity.query = ""; refresh(); return true }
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
        val my = ++loadGen
        HistoryStore.entries { list ->
            if (isDestroyed) return@entries
            // Sorting and the lowercase search fields are the heavy part: keep them off the UI thread.
            App.bg.execute {
                val sorted = list.sortedWith(compareByDescending<HistoryEntry> { it.time }.thenByDescending { it.id })
                val hay = sorted.map { HistoryLog.haystack(it) }
                App.ui { if (!isDestroyed && my == loadGen) { all = sorted; haystacks = hay; refresh() } }
            }
        }
    }

    private fun refresh() {
        rows.clear()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        var day: LocalDate? = null
        for (entry in HistoryLog.filter(all, haystacks, query)) {
            val date = Instant.ofEpochMilli(entry.time).atZone(zone).toLocalDate()
            if (date != day) { day = date; rows += Row.Day(dayLabel(date, today)) }
            rows += Row.Item(entry)
        }
        adapter.notifyDataSetChanged()
        empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        empty.text = if (all.isEmpty()) "No searches yet. Searches, translations and opened codes appear here, on this device only."
            else "Nothing matches “$query”."
    }

    private fun dayLabel(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }

    private fun openEntry(entry: HistoryEntry) {
        val url = entry.url
        val uri = Uri.parse(url)
        val isWeb = uri.scheme == "https" || (uri.scheme == "http" && Net.isLocalHost(uri.host.orEmpty()))
        if (url.isNotEmpty() && entry.kind == HistoryKind.CODE) {
            openBrowser(url) // a scanned code was opened outside the app, as it is again now
        } else if (url.isNotEmpty() && isWeb) {
            // Opening a saved result asks the provider again: the same network rules apply as
            // when it was first searched.
            val feature = featureOf(entry.kind)
            if (!Net.allowed(feature)) { toast(if (Prefs.offline) "Offline mode is on" else "Network for “$feature” is turned off in settings"); return }
            webFeature = feature
            if (!Prefs.resultsInBrowser) showWeb(url)
            else if (!Web.customTab(this, url, (resources.displayMetrics.heightPixels * 0.6f).toInt())) toast("No browser to open the page")
        } else {
            if (entry.text.isEmpty()) { toast("Nothing to open"); return }
            copySensitive(entry.text)
            if (android.os.Build.VERSION.SDK_INT < 33) toast("Copied")
        }
    }

    /** The network feature of the result shown in the panel, checked on every page request. */
    private var webFeature = Net.SEARCH

    private fun featureOf(kind: String) = when (kind) {
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> Net.IMAGE
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> Net.TRANSLATE
        HistoryKind.AI -> Net.AI
        else -> Net.SEARCH
    }

    private fun showWeb(url: String) {
        if (web == null) {
            web = Web.create(this, feature = { webFeature }, onExternal = { openBrowser(it.toString()) }, onPage = { _ -> }).also {
                webHost.addView(it, ViewGroup.LayoutParams(-1, -1))
            }
        }
        webTitle.text = Uri.parse(url).host ?: "Results"
        webPanel.visibility = View.VISIBLE
        if (org.quesel.net.Net.isAllowedPageUrl(url)) web?.loadUrl(url)
    }

    private fun closeWeb() {
        webPanel.visibility = View.GONE
        web?.apply { stopLoading(); loadUrl("about:blank"); clearHistory() }
    }

    private fun openBrowser(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast("No browser found") }
    }

    private fun confirmDelete(entry: HistoryEntry) {
        MaterialAlertDialogBuilder(this).setTitle("Delete this entry?")
            .setPositiveButton("Delete") { _, _ -> HistoryStore.delete(entry.id) { ok -> reload(); if (!ok) toast("Could not delete") } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmClear() {
        if (all.isEmpty()) { toast("History is empty"); return }
        MaterialAlertDialogBuilder(this).setTitle("Clear search history?")
            .setMessage("All entries and thumbnails are deleted. This cannot be undone.")
            .setPositiveButton("Clear") { _, _ -> HistoryStore.clear { ok -> reload(); toast(if (ok) "History cleared" else "Could not clear the history") } }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ list rows
    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size

        override fun getItemViewType(position: Int) = if (rows[position] is Row.Day) 1 else 0

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            if (viewType == 1) DayHolder(dayView()) else rowHolder()

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is Row.Day -> (holder as DayHolder).text.text = row.label
                is Row.Item -> bind(holder as RowHolder, row.entry)
            }
        }
    }

    private fun dayView() = TextView(this).apply {
        setTextAppearance(styleAttr(com.google.android.material.R.attr.textAppearanceTitleSmall))
        setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
        setPadding(dp(24), dp(18), dp(24), dp(6))
    }

    private fun rowHolder(): RowHolder {
        val icon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            imageTintList = ColorStateList.valueOf(MaterialColors.getColor(list, androidx.appcompat.R.attr.colorPrimary))
        }
        val title = TextView(this).apply {
            setTextAppearance(styleAttr(com.google.android.material.R.attr.textAppearanceBodyLarge))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        val meta = TextView(this).apply {
            setTextAppearance(styleAttr(com.google.android.material.R.attr.textAppearanceLabelSmall))
            setTextColor(MaterialColors.getColor(list, com.google.android.material.R.attr.colorOnSurfaceVariant))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) }
            addView(title); addView(meta)
        }
        val thumb = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginStart = dp(12) }
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(MaterialColors.getColor(list, com.google.android.material.R.attr.colorSurfaceContainerHighest))
            }
            clipToOutline = true
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(icon); addView(column); addView(thumb)
        }
        val card = MaterialCardView(this, null, com.google.android.material.R.attr.materialCardViewFilledStyle).apply {
            radius = dp(16).toFloat()
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(12), dp(3), dp(12), dp(3)) }
            addView(row)
        }
        return RowHolder(card, icon, title, meta, thumb)
    }

    private fun bind(holder: RowHolder, entry: HistoryEntry) {
        holder.icon.setImageResource(iconFor(entry.kind))
        holder.title.text = entry.text.ifBlank { titleFor(entry.kind) }
        holder.meta.text = buildString {
            append(providerLabel(entry))
            if (entry.from.isNotEmpty() && entry.to.isNotEmpty()) append(" · ").append(entry.from).append(" → ").append(entry.to)
            append(" · ").append(timeLabel(entry.time))
        }
        holder.thumb.setImageDrawable(null)
        val file = HistoryStore.thumbnailFile(entry)
        holder.thumb.visibility = if (file != null) View.VISIBLE else View.GONE
        holder.thumb.tag = entry.id
        if (file != null) {
            val cached = thumbs.get(entry.id)
            if (cached != null) holder.thumb.setImageBitmap(cached) else App.bg.execute {
                // The file is 320 px; the 52 dp view shows ~160 px at 3x.
                val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = 2 })
                if (bitmap != null) thumbs.put(entry.id, bitmap)
                App.ui { if (holder.thumb.tag == entry.id) holder.thumb.setImageBitmap(bitmap) }
            }
        }
        holder.itemView.setOnClickListener { openEntry(entry) }
        holder.itemView.setOnLongClickListener { confirmDelete(entry); true }
    }

    private fun iconFor(kind: String) = when (kind) {
        HistoryKind.TEXT -> R.drawable.ic_search
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> R.drawable.ic_image_search
        HistoryKind.AI -> R.drawable.ic_ai
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> R.drawable.ic_translate
        HistoryKind.CODE -> R.drawable.ic_qr
        else -> R.drawable.ic_history
    }

    private fun titleFor(kind: String) = when (kind) {
        HistoryKind.IMAGE -> "Image search"
        HistoryKind.IMAGE_TEXT -> "Image search with words"
        HistoryKind.AI -> "AI question"
        HistoryKind.TRANSLATE -> "Translation"
        HistoryKind.TRANSLATE_SCREEN -> "Screen translation"
        HistoryKind.CODE -> "Code"
        else -> "Search"
    }

    private fun providerLabel(entry: HistoryEntry): String = when (entry.kind) {
        HistoryKind.TEXT -> TEXT_ENGINES[entry.provider] ?: entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.IMAGE, HistoryKind.IMAGE_TEXT -> Engines.IMAGE_NAMES[entry.provider] ?: entry.provider
        HistoryKind.TRANSLATE, HistoryKind.TRANSLATE_SCREEN -> Engines.TRANSLATOR_NAMES[entry.provider]
            ?: if (entry.provider == "gt") "Google Translate" else entry.provider.replaceFirstChar { it.uppercase() }
        HistoryKind.AI -> entry.provider.ifBlank { "AI" }
        HistoryKind.CODE -> "Code" + if (entry.provider.isNotBlank()) " · " + entry.provider.replace('_', ' ') else ""
        else -> entry.provider
    }

    private fun timeLabel(time: Long) =
        TIME_FORMAT.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()))

    private fun styleAttr(attr: Int): Int {
        val value = android.util.TypedValue()
        theme.resolveAttribute(attr, value, true)
        return value.resourceId
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private val TEXT_ENGINES = mapOf("duckduckgo" to "DuckDuckGo", "google" to "Google", "bing" to "Bing",
            "startpage" to "Startpage", "brave" to "Brave", "ecosia" to "Ecosia", "qwant" to "Qwant",
            "searxng" to "SearXNG", "custom" to "Custom")
        private val TIME_FORMAT = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
    }
}
