package org.quesel.ui

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.Patterns
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLinks
import java.util.Currency
import java.util.Locale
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
 * currency amounts. The platform's optional [TextClassifier] covers date and address forms a
 * regex misses; the quick regex pass runs on [App.work] and publishes by itself, while the
 * classifier runs on [App.bg] as one call in flight with one replaceable request ([EntityJobs]),
 * so a phone whose system classifier times out never holds an interactive worker or an outdated
 * selection. This file makes no network requests; the pure line and title work lives in
 * [EntityText].
 */
object EntityFinder {
    /** One smart action: a label, the [Intent] to run, or a web [query] for the overlay's search path. */
    class Action(val label: String, val intent: Intent, val query: String? = null)

    private val ENTITY_TYPES = listOf(TextClassifier.TYPE_ADDRESS, TextClassifier.TYPE_DATE, TextClassifier.TYPE_DATE_TIME)
    /** The quick pass only scans this much: more is unusual and its cost would land on the UI thread. */
    private const val QUICK_LIMIT = 4096
    /** The slow pass scans more, but a stitched long screenshot must not make the classifier and
     *  the address/date regexes walk hundreds of KB on the background pool. */
    private const val SLOW_LIMIT = 16 * 1024
    private val ISO_DAY = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /** The classifier lane: bounded-sample caches, one call in flight and the timeout backoff. */
    private val jobs = EntityJobs(
        quickKey = { sampleOf(it, QUICK_LIMIT) },
        slowKey = { sampleOf(it, SLOW_LIMIT) },
        quick = { quick(it) },
        slow = { sample, classify -> slowActions(sample, classify).let { it.actions to it.classifierMs } },
    )

    /** Cached links, e-mail addresses, phone numbers and classifier actions; never scans here. */
    fun find(text: String): List<Action> = jobs.cached(text)

    /** The quick pass now, then the slow pass when it answers; [done] may run twice. */
    fun findAsync(text: String, done: (List<Action>) -> Unit) = jobs.async(text, done)

    /** Computes what [findAsync] would add and calls [done] on the UI thread when it answers. */
    fun prefetch(text: String, done: () -> Unit) = jobs.prefetch(text, done)

    /** Drops cached selection text and the pending request; a pass already running publishes nothing. */
    fun clear() = jobs.clear()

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
            else -> quick(sampleOf(t, QUICK_LIMIT))
        }
    }

    // ------------------------------------------------------------------ quick pass

    /** [text] cut at a word boundary near [limit]: both passes read the start of a long page. */
    private fun sampleOf(text: String, limit: Int): String = if (text.length <= limit) text else {
        val cut = text.lastIndexOfAny(charArrayOf(' ', '\n', '\t'), limit)
        text.substring(0, if (cut > 0) cut else limit)
    }

    /** Quesel's own patterns over [sample], already cut to [QUICK_LIMIT]. */
    private fun quick(sample: String): List<Action> {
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

    // ------------------------------------------------------------------ slow pass

    private class Slow(val actions: List<Action>, val classifierMs: Long)

    /** Local patterns plus, unless the classifier is paused, its dates and addresses over [sample]. */
    private fun slowActions(sample: String, classify: Boolean): Slow {
        val actions = LinkedHashMap<String, Action>()
        val addressed = ArrayList<IntRange>()
        val dated = ArrayList<IntRange>()
        fun add(key: String, a: Action) { if (actions.size < 12) actions.putIfAbsent(key, a) }

        val parsed = Dates.find(sample, System.currentTimeMillis(), dayFirst = dayFirst())
        val lines by lazy { EntityText.splitLines(sample) }
        val classified = if (classify) classifyLinks(sample) else Classified(emptyList(), 0)
        for (link in classified.links) {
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

        return Slow(actions.values.toList(), classified.tookMs)
    }

    private class Link(val start: Int, val end: Int, val type: String)
    private class Classified(val links: List<Link>, val tookMs: Long)

    /** The platform classifier's links; [tookMs] lets the caller notice a device where it times out. */
    private fun classifyLinks(text: String): Classified {
        if (!org.quesel.Prefs.textClassifier) return Classified(emptyList(), 0)
        val started = SystemClock.elapsedRealtime()
        val links = runSafely {
            val tc = App.instance.getSystemService(TextClassificationManager::class.java).textClassifier
            val request = TextLinks.Request.Builder(text)
                .setEntityConfig(TextClassifier.EntityConfig.Builder().setIncludedTypes(ENTITY_TYPES).build())
                .build()
            val found = tc.generateLinks(request) ?: return@runSafely emptyList<Link>()
            val out = ArrayList<Link>()
            for (link in found.links) {
                for (j in 0 until link.entityCount) {
                    // A link type that cannot be read is no action, not a failed pass.
                    val type = runSafely { link.getEntity(j) }.getOrNull() ?: continue
                    if (type in ENTITY_TYPES) out += Link(link.start, link.end, type)
                }
            }
            out
        }.getOrDefault(emptyList()) // no classifier model on the device: the regex fallbacks answer
        return Classified(links, SystemClock.elapsedRealtime() - started)
    }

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

    /** Addresses with a house number, a capitalised street name and a common street suffix. */
    private val ADDRESS = Regex(
        """(?<![\p{L}\d])\d{1,5}[A-Z]?[ \t]+(?:[A-Z][\p{L}'’.-]*[ \t]+){1,5}(?:Street|St\.?|Road|Rd\.?|Avenue|Ave\.?|Boulevard|Blvd\.?|Lane|Ln\.?|Drive|Dr\.?|Way|Place|Pl\.?|Square|Court|Terrace|Highway|Route|Close|Crescent|Gardens|Grove|Hill|Park|Row)(?=[\s,.;]|$)(?:,[^\n,]{2,60}){0,2}""",
    )
}
