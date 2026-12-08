package org.quesel.core.text

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** A date, or a date and time, found in text. [hasDate] is false when only a clock time was found. */
class FoundDate(val startMillis: Long, val allDay: Boolean, val text: String, val start: Int, val end: Int, val hasDate: Boolean)

/**
 * Finds dates and times in the common forms found on screens: "2026-12-08", "08.12.2026",
 * "12/08/2026", "8 December 2026", "Dec 8", optionally followed by a time ("7:30 pm"). A date
 * without a time is an all-day match; a time on its own is today (tomorrow when it has passed).
 *
 * This is the fallback for the platform TextClassifier, so it does not try to understand natural
 * language ("next Friday") and only parses what it can do reliably.
 */
object Dates {
    private val MONTHS = mapOf(
        "jan" to 1, "feb" to 2, "mar" to 3, "apr" to 4, "may" to 5, "jun" to 6,
        "jul" to 7, "aug" to 8, "sep" to 9, "oct" to 10, "nov" to 11, "dec" to 12,
    )
    private const val MONTH_NAMES =
        """jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?"""

    private val iso = Regex("""(?<![\d])(\d{4})[-/.](\d{1,2})[-/.](\d{1,2})(?![\d])""")
    private val numeric = Regex("""(?<![\d])(\d{1,2})([-/.])(\d{1,2})\2(\d{4})(?![\d])""")
    // With dots only as dd.MM.yy, so version numbers ("1.2.10", "v2.3.14.1") are not dates.
    private val numericShort = Regex(
        """(?<!\d)(?<!\d\.)(?=\d{2}\.\d{2}\.\d{2}(?!\d|\.\d)|\d{1,2}[-/])(\d{1,2})([-/.])(\d{1,2})\2(\d{2})(?!\d|\.\d)""")
    private val dayMonth = Regex(
        """(?<![\p{L}\d])(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTH_NAMES)\.?(?:,?\s+(\d{4}|\d{2}(?![\d:])))?(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private val monthDay = Regex(
        """(?<![\p{L}\d])($MONTH_NAMES)\.?\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}|\d{2}(?![\d:])))?(?![\p{L}\d])""",
        RegexOption.IGNORE_CASE,
    )
    private val clock = Regex(
        """(?<![\d:])(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([ap]\.?m\.?)?(?![\d:])""",
        RegexOption.IGNORE_CASE,
    )
    private val clockMeridiem = Regex("""(?<![\p{L}\d])(\d{1,2})\s*([ap]\.?m\.?)(?![\p{L}])""", RegexOption.IGNORE_CASE)

    private class RawDate(val start: Int, val end: Int, val date: LocalDate)
    private class RawTime(val start: Int, val end: Int, val time: LocalTime)

    /**
     * Dates in [text] with [now]'s year for dates written without one. With [dayFirst] (the
     * European order) "12/08/2026" is 12 August; otherwise it is 8 December.
     */
    fun find(text: String, now: Long, zone: ZoneId = ZoneId.systemDefault(), dayFirst: Boolean = true): List<FoundDate> {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val dates = findDates(text, today.year, dayFirst)
        val times = findTimes(text)
        val used = BooleanArray(times.size)
        val out = ArrayList<FoundDate>()
        for (d in dates) {
            val lineStart = text.lastIndexOf('\n', d.start - 1) + 1
            val lineEnd = text.indexOf('\n', d.end).let { if (it < 0) text.length else it }
            var picked = -1
            var best = Int.MAX_VALUE
            for ((i, t) in times.withIndex()) {
                if (t.start < lineStart || t.end > lineEnd) continue
                if (t.start < d.end && d.start < t.end) continue
                val distance = if (t.start >= d.end) t.start - d.end else d.start - t.end
                if (distance < best) { best = distance; picked = i }
            }
            if (picked >= 0) {
                used[picked] = true
                val t = times[picked]
                val start = minOf(d.start, t.start)
                val end = maxOf(d.end, t.end)
                val millis = LocalDateTime.of(d.date, t.time).atZone(zone).toInstant().toEpochMilli()
                out += FoundDate(millis, false, text.substring(start, end), start, end, true)
            } else {
                out += FoundDate(d.date.atStartOfDay(zone).toInstant().toEpochMilli(), true, text.substring(d.start, d.end), d.start, d.end, true)
            }
        }
        // A time on its own: today, or tomorrow once it is more than an hour in the past.
        for ((i, t) in times.withIndex()) {
            if (used[i]) continue
            var date = today
            var millis = LocalDateTime.of(date, t.time).atZone(zone).toInstant().toEpochMilli()
            if (millis < now - 3_600_000L) {
                date = date.plusDays(1)
                millis = LocalDateTime.of(date, t.time).atZone(zone).toInstant().toEpochMilli()
            }
            out += FoundDate(millis, false, text.substring(t.start, t.end), t.start, t.end, false)
        }
        return out.sortedBy { it.start }
    }

    private fun findDates(text: String, year: Int, dayFirst: Boolean): List<RawDate> {
        val out = ArrayList<RawDate>()
        fun add(m: MatchResult, date: LocalDate?) {
            if (date == null) return
            val start = m.range.first
            val end = m.range.last + 1
            if (out.any { it.start < end && start < it.end }) return
            out += RawDate(start, end, date)
        }
        for (m in iso.findAll(text)) {
            val g = m.groupValues
            add(m, localDate(g[1].toIntOrNull(), g[2].toIntOrNull(), g[3].toIntOrNull()))
        }
        for (m in numeric.findAll(text)) {
            val g = m.groupValues
            val a = g[1].toIntOrNull() ?: continue
            val b = g[3].toIntOrNull() ?: continue
            val y = g[4].toIntOrNull() ?: continue
            add(m, if (dayFirst) localDate(y, b, a) else localDate(y, a, b))
        }
        for (m in numericShort.findAll(text)) {
            val g = m.groupValues
            val a = g[1].toIntOrNull() ?: continue
            val b = g[3].toIntOrNull() ?: continue
            val y = 2000 + (g[4].toIntOrNull() ?: continue)
            add(m, if (dayFirst) localDate(y, b, a) else localDate(y, a, b))
        }
        for (m in dayMonth.findAll(text)) {
            val g = m.groupValues
            val day = g[1].toIntOrNull() ?: continue
            val month = month(g[2]) ?: continue
            val y = if (g[3].isEmpty()) year else yearOf(g[3]) ?: continue
            add(m, localDate(y, month, day))
        }
        for (m in monthDay.findAll(text)) {
            val g = m.groupValues
            val month = month(g[1]) ?: continue
            val day = g[2].toIntOrNull() ?: continue
            val y = if (g[3].isEmpty()) year else yearOf(g[3]) ?: continue
            add(m, localDate(y, month, day))
        }
        return out.sortedBy { it.start }
    }

    private fun findTimes(text: String): List<RawTime> {
        val out = ArrayList<RawTime>()
        fun add(m: MatchResult, hour: Int?, minute: Int?) {
            if (hour == null || minute == null || minute !in 0..59) return
            val start = m.range.first
            val end = m.range.last + 1
            if (out.any { it.start < end && start < it.end }) return
            out += RawTime(start, end, LocalTime.of(hour, minute))
        }
        for (m in clock.findAll(text)) {
            val g = m.groupValues
            var hour = g[1].toIntOrNull() ?: continue
            val minute = g[2].toIntOrNull() ?: continue
            val meridiem = g[4].lowercase().replace(".", "")
            when {
                meridiem.startsWith("a") -> { if (hour !in 1..12) continue; if (hour == 12) hour = 0 }
                meridiem.startsWith("p") -> { if (hour !in 1..12) continue; if (hour != 12) hour += 12 }
                hour !in 0..23 -> continue
            }
            add(m, hour, minute)
        }
        for (m in clockMeridiem.findAll(text)) {
            val g = m.groupValues
            var hour = g[1].toIntOrNull() ?: continue
            if (hour !in 1..12) continue
            if (g[2].lowercase().startsWith("p") && hour != 12) hour += 12
            if (g[2].lowercase().startsWith("a") && hour == 12) hour = 0
            add(m, hour, 0)
        }
        return out.sortedBy { it.start }
    }

    private fun localDate(year: Int?, month: Int?, day: Int?): LocalDate? {
        if (year == null || month == null || day == null) return null
        if (year !in 1900..2200 || month !in 1..12 || day !in 1..31) return null
        return runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }

    private fun month(name: String): Int? = MONTHS[name.lowercase().take(3)]

    private fun yearOf(s: String): Int? = s.toIntOrNull()?.let { if (it in 0..99) 2000 + it else it }
}
