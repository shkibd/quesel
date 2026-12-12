package org.quesel.ui

import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.Patterns
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLinks
import java.util.Currency
import java.util.Locale
import java.util.concurrent.CompletableFuture
import org.quesel.App
import org.quesel.runSafely
import org.quesel.R
import org.quesel.core.net.WebLinks
import org.quesel.core.text.CodeText
import org.quesel.core.text.Dates
import org.quesel.core.text.EntityText
import org.quesel.core.text.FoundDate
import org.quesel.core.text.FoundMoney
import org.quesel.core.text.Money
import org.quesel.core.text.TextLineSpan

/**
 * Smart actions for text found on screen: links, e-mail, phone numbers, dates, addresses and
 * currency amounts. The platform's on-device [TextClassifier] finds dates and addresses in the
 * forms a regex would miss; small regexes cover the frequent forms (and devices without the
 * classifier model) and prices everywhere. This file makes no network requests. The pure line
 * and title work lives in [EntityText].
 *
 * [find] only reads the cache, so it is safe on the UI thread. [findAsync] and [prefetch] do the
 * classifier work on the background pool; they never touch the classifier on the calling thread.
 */
object EntityFinder {
    /** One smart action: a label, the [Intent] to run, or a web [query] for the overlay's search path. */
    class Action(val label: String, val intent: Intent, val query: String? = null)

    private val ENTITY_TYPES = listOf(TextClassifier.TYPE_ADDRESS, TextClassifier.TYPE_DATE, TextClassifier.TYPE_DATE_TIME)

    /** The quick pass only scans this much: more is unusual and its cost would land on the UI thread. */
    private const val QUICK_LIMIT = 4096
    /** The slow pass scans more than the quick one, but a stitched long screenshot must not make
     *  the classifier and the address/date regexes walk hundreds of KB on the background pool. */
    private const val SLOW_LIMIT = 16 * 1024
    private val ISO_DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /** Results of the slower pass, by text. Cleared when the overlay closes (see [clear]). */
    private val cache = LinkedHashMap<String, List<Action>>()
    private val quickCache = LinkedHashMap<String, List<Action>>()
    private val running = HashMap<String, CompletableFuture<List<Action>>>()
    private var session = 0

    /** Cached links, e-mail addresses and phone numbers; never scans on the calling thread. */
    fun find(text: String): List<Action> {
        val slow = synchronized(cache) { cache[text] }.orEmpty()
        return merge(quickFromCache(text), slow)
    }

    /** [find] plus the on-device classifier's dates and addresses, computed off the UI thread. */
    fun findAsync(text: String, done: (List<Action>) -> Unit) {
        val hit = synchronized(cache) { cache[text]?.takeIf { quickCache.containsKey(text) } }
        if (hit != null) { App.ui { done(merge(quickFromCache(text), hit)) }; return }
        val my = currentSession()
        start(text, my).whenComplete { slow, _ ->
            if (my == currentSession()) App.ui { done(merge(quickFromCache(text), slow.orEmpty())) }
        }
    }

    /** Computes what [findAsync] would add and calls [done] on the UI thread when it is cached. */
    fun prefetch(text: String, done: () -> Unit) {
        if (synchronized(cache) { cache.containsKey(text) && quickCache.containsKey(text) }) return
        val my = currentSession()
        start(text, my).whenComplete { _, _ -> if (my == currentSession()) App.ui { done() } }
    }

    /** Drops cached selection text and invalidates any classifier pass still running. */
    fun clear() {
        synchronized(cache) { session++; cache.clear(); quickCache.clear() }
        synchronized(running) { running.clear() }
    }

    private fun currentSession(): Int = synchronized(cache) { session }

    /** One classifier pass per text: callers share the running future instead of queuing a copy. */
    private fun start(text: String, my: Int): CompletableFuture<List<Action>> {
        synchronized(running) {
            running[text]?.let { return it }
            val future = CompletableFuture<List<Action>>()
            running[text] = future
            App.work.execute {
                // The three platform regexes are the UI-thread cost this pass exists to avoid.
                val quick = if (synchronized(cache) { quickCache.containsKey(text) }) null else quick(text)
                if (quick != null) synchronized(cache) {
                    if (my == session) {
                        quickCache[text] = quick
                        while (quickCache.size > 24) quickCache.remove(quickCache.keys.first())
                    }
                }
                // A classifier pass that fails on this device still leaves the quick actions.
                val result = runSafely { slowActions(text, my) }.getOrNull().orEmpty()
                synchronized(running) { if (running[text] === future) running.remove(text) }
                future.complete(result)
            }
            return future
        }
    }

    /** Schemes a scanned code may hand to another app; file:, content:, intent:, javascript: are not among them. */
    private val CODE_SCHEMES = setOf("http", "https", "mailto", "tel", "sms", "smsto", "geo", "wifi")
    /** Schemes whose payload becomes an intent URI another app parses; control characters are refused there. */
    private val URI_INTENT_SCHEMES = setOf("http", "https", "mailto", "tel", "sms", "smsto", "geo")

    /**
     * Actions for a decoded QR/barcode payload: open a URL, mail, phone, map or messaging app.
     * A payload naming any other scheme is not an action at all.
     */
    fun forCode(payload: String): List<Action> {
        val t = payload.trim()
        // vCard/vEvent payloads are records, not actions ("BEGIN:" is not a scheme to hand over).
        if (t.startsWith("BEGIN:VCARD", true) || t.startsWith("BEGIN:VEVENT", true)) return emptyList()
        val scheme = Uri.parse(t).scheme?.lowercase()
        if (scheme != null && scheme !in CODE_SCHEMES) return emptyList()
        // A web code must be absolute with a host: "https:///path" and "http:evil" are not.
        if ((scheme == "http" || scheme == "https") && !WebLinks.isHttpUrl(t)) return emptyList()
        // A line break or NUL in an intent URI could get a second value in the other app. Plain
        // text still goes to quick(t): its line breaks are text and its links are extracted there.
        if (scheme in URI_INTENT_SCHEMES && CodeText.hasControlCharacters(t)) return emptyList()
        return when {
            t.startsWith("http://", true) || t.startsWith("https://", true) -> listOf(Action(App.instance.getString(R.string.set_open_link), Intent(Intent.ACTION_VIEW, Uri.parse(t))))
            t.startsWith("mailto:", true) -> listOf(Action(App.instance.getString(R.string.set_open), Intent(Intent.ACTION_SENDTO, Uri.parse(t))))
            t.startsWith("tel:", true) -> listOf(Action(App.instance.getString(R.string.set_open), Intent(Intent.ACTION_DIAL, Uri.parse(t))))
            // ACTION_SENDTO wants the smsto: form; never a call, only the message composer.
            t.startsWith("sms:", true) -> listOf(Action(App.instance.getString(R.string.set_open), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + t.substring(4)))))
            t.startsWith("smsto:", true) -> listOf(Action(App.instance.getString(R.string.set_open), Intent(Intent.ACTION_SENDTO, Uri.parse(t))))
            t.startsWith("geo:", true) -> listOf(Action(App.instance.getString(R.string.set_open), Intent(Intent.ACTION_VIEW, Uri.parse(t))))
            t.startsWith("WIFI:", true) -> listOf(Action(App.instance.getString(R.string.set_wifi_settings), Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)))
            else -> quick(t)
        }
    }

    // ------------------------------------------------------------------ quick pass

    /** [text] cut at a word boundary near [limit]: the passes read the start of a long page. */
    private fun sampleOf(text: String, limit: Int): String = if (text.length <= limit) text else {
        val cut = text.lastIndexOfAny(charArrayOf(' ', '\n', '\t'), limit)
        text.substring(0, if (cut > 0) cut else limit)
    }

    private fun quick(text: String): List<Action> {
        val sample = sampleOf(text, QUICK_LIMIT)
        val out = LinkedHashMap<String, Action>()
        fun add(key: String, a: Action) { if (out.size < 8) out.putIfAbsent(key, a) }
        Patterns.WEB_URL.matcher(sample).let { m ->
            while (m.find()) {
                val raw = m.group().trimEnd('.', ',', ')', ';')
                if (raw.contains('@') || !raw.contains('.')) continue
                // "httpbin.org" starts with "http" too: only the two real schemes carry one.
                val url = if (raw.startsWith("http://", true) || raw.startsWith("https://", true)) raw else "https://$raw"
                add("u:$url", Action(raw.removePrefix("https://").removePrefix("http://").take(40), Intent(Intent.ACTION_VIEW, Uri.parse(url))))
            }
        }
        Patterns.EMAIL_ADDRESS.matcher(sample).let { m ->
            while (m.find()) add("e:" + m.group(), Action(m.group(), Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:" + m.group()))))
        }
        Patterns.PHONE.matcher(sample).let { m ->
            while (m.find()) {
                val p = m.group(); val digits = p.count { it.isDigit() }
                if (digits in 7..15 && !p.contains('.') && !ISO_DAY.matches(p.trim()))
                    add("p:$digits" + p.filter { it.isDigit() }, Action(p.trim(), Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + p.filter { it.isDigit() || it == '+' }))))
            }
        }
        return out.values.toList()
    }

    /** [quick] once per text (computed by [start]): the action bar re-reads it for every tap. */
    private fun quickFromCache(text: String): List<Action> = synchronized(cache) { quickCache[text] }.orEmpty()

    // ------------------------------------------------------------------ slow pass

    private fun slowActions(text: String, my: Int): List<Action>? {
        val cached = synchronized(cache) { cache[text] }
        if (cached != null) return cached
        val sample = sampleOf(text, SLOW_LIMIT)
        val actions = LinkedHashMap<String, Action>()
        val addressed = ArrayList<IntRange>()
        val dated = ArrayList<IntRange>()
        fun add(key: String, a: Action) { if (actions.size < 12) actions.putIfAbsent(key, a) }

        val parsed = Dates.find(sample, System.currentTimeMillis(), dayFirst = dayFirst())
        val lines by lazy { EntityText.splitLines(sample) }
        for (link in classifyLinks(sample)) {
            val value = sample.substring(link.start, link.end).trim()
            if (value.isEmpty()) continue
            when (link.type) {
                TextClassifier.TYPE_ADDRESS -> {
                    if (value.count { it.isLetter() } < 3) continue
                    addressed += link.start until link.end
                    add("a:$value", maps(value))
                }
                TextClassifier.TYPE_DATE, TextClassifier.TYPE_DATE_TIME -> {
                    dated += link.start until link.end
                    // Relative dates ("tomorrow") have no date in the text and a bare time is not
                    // one: a calendar event from either would land on the wrong day.
                    val at = parsed.firstOrNull { it.hasDate && it.start < link.end && link.start < it.end } ?: continue
                    if (actions.size < 12) add("c:$value", calendar(lines, at))
                }
            }
        }
        // Regex fallbacks: what the classifier did not find on this device.
        for (m in ADDRESS.findAll(sample)) {
            val range = m.range
            if (addressed.any { it overlaps range }) continue
            val value = m.value.trimEnd(',', ';')
            add("a:$value", maps(value))
        }
        for (d in parsed) {
            if (!d.hasDate) continue
            if (dated.any { it overlaps (d.start until d.end) }) continue
            if (actions.size < 12) add("d:${d.start}:${d.end}", calendar(lines, d))
        }
        for (m in Money.find(sample)) convert(m)?.let { add("m:${m.currency}:${m.amount}:${m.start}", it) }

        val result = actions.values.toList()
        synchronized(cache) {
            if (my != session) return null
            cache[text] = result
            while (cache.size > 24) cache.remove(cache.keys.first())
        }
        return result
    }

    private class Link(val start: Int, val end: Int, val type: String)

    private fun classifyLinks(text: String): List<Link> = if (!org.quesel.Prefs.textClassifier) emptyList() else runSafely {
        val tc = App.instance.getSystemService(TextClassificationManager::class.java).textClassifier
        val request = TextLinks.Request.Builder(text)
            .setEntityConfig(TextClassifier.EntityConfig.Builder().setIncludedTypes(ENTITY_TYPES).build())
            .build()
        val links = tc.generateLinks(request) ?: return emptyList()
        val out = ArrayList<Link>()
        for (link in links.links) {
            for (j in 0 until link.entityCount) {
                // A link type that cannot be read is no action, not a failed pass.
                val type = runSafely { link.getEntity(j) }.getOrNull() ?: continue
                if (type in ENTITY_TYPES) out += Link(link.start, link.end, type)
            }
        }
        out
    }.getOrDefault(emptyList()) // no classifier model on the device: the regex fallbacks answer

    private fun maps(address: String) = Action(App.instance.getString(R.string.set_open_in_maps), Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address))))

    private fun calendar(lines: List<TextLineSpan>, at: FoundDate): Action {
        val intent = Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
        val title = EntityText.title(lines, at.start, at.end)
        if (title.isNotEmpty()) intent.putExtra(CalendarContract.Events.TITLE, title)
        intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, at.startMillis)
        intent.putExtra(CalendarContract.Events.DTSTART, at.startMillis)
        intent.putExtra(CalendarContract.Events.ALL_DAY, at.allDay)
        return Action(App.instance.getString(R.string.set_add_to_calendar), intent)
    }

    private fun convert(m: FoundMoney): Action? {
        // The device's currency is optional: without it the conversion action is left out.
        val local = runSafely { Currency.getInstance(Locale.getDefault()).currencyCode }.getOrNull() ?: return null
        if (m.currency == local) return null
        val query = "${Money.decimal(m.amount, m.currency)} ${m.currency} to $local"
        return Action(App.instance.getString(R.string.set_convert_web, m.text.trim().take(24)), Intent(), query)
    }

    /** The device's date order, so "12/08/2026" means what the user's locale says it means. */
    private fun dayFirst(): Boolean = runSafely {
        DateFormat.getDateFormatOrder(App.instance).firstOrNull() == 'd'
    }.getOrDefault(true) // no date-format service: fall back to the more common day-first order

    private infix fun IntRange.overlaps(o: IntRange) = first < o.last + 1 && o.first < last + 1

    private fun merge(fast: List<Action>, slow: List<Action>): List<Action> = (fast + slow).take(12)

    /** Addresses with a house number, a capitalised street name and a common street suffix. */
    private val ADDRESS = Regex(
        """(?<![\p{L}\d])\d{1,5}[A-Z]?[ \t]+(?:[A-Z][\p{L}'’.-]*[ \t]+){1,5}(?:Street|St\.?|Road|Rd\.?|Avenue|Ave\.?|Boulevard|Blvd\.?|Lane|Ln\.?|Drive|Dr\.?|Way|Place|Pl\.?|Square|Court|Terrace|Highway|Route|Close|Crescent|Gardens|Grove|Hill|Park|Row)(?=[\s,.;]|$)(?:,[^\n,]{2,60}){0,2}""",
    )
}
