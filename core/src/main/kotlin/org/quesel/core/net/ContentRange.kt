package org.quesel.core.net

/**
 * A `Content-Range` value of a `206` response: bytes [start]..[end] of a file whose complete
 * length is [total], or null for that length when the server wrote `*` (unknown).
 */
class ContentRange private constructor(val start: Long, val end: Long, val total: Long?) {
    companion object {
        /**
         * Parses `bytes <start>-<end>/<total>` (RFC 9110), the one unit a range download uses:
         * null when [value] is missing, malformed, uses another unit, or the range is invalid.
         * A `*` total parses to null; the unsatisfied form (a `*` before the slash) has no start
         * and is not a continuation.
         */
        fun parse(value: String?): ContentRange? {
            val v = value?.trim() ?: return null
            if (!v.startsWith("bytes ", ignoreCase = true)) return null
            val spec = v.substring(6).trim()
            val slash = spec.indexOf('/')
            if (slash <= 0 || spec.indexOf('/', slash + 1) >= 0) return null
            val dash = spec.indexOf('-')
            if (dash <= 0 || dash > slash) return null
            val start = number(spec.substring(0, dash)) ?: return null
            val end = number(spec.substring(dash + 1, slash)) ?: return null
            val totalText = spec.substring(slash + 1)
            val total = if (totalText == "*") null else (number(totalText) ?: return null)
            if (end < start || (total != null && end >= total)) return null
            return ContentRange(start, end, total)
        }

        /**
         * Whether [value] continues a file that already has [have] bytes and is pinned at
         * [size]: it starts exactly at [have], and a known total matches the pin.
         */
        fun continues(value: String?, have: Long, size: Long): Boolean {
            val range = parse(value) ?: return false
            return range.start == have && (range.total == null || range.total == size)
        }

        /** [s] as a plain non-negative decimal Long (no sign, spaces or suffix), or null. */
        private fun number(s: String): Long? {
            if (s.isEmpty() || s.any { it !in '0'..'9' }) return null
            return s.toLongOrNull()
        }
    }
}
