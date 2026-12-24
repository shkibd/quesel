package org.quesel.core.audio

import org.quesel.core.json.MiniJson

/** A song a lookup named; [album] and [url] are empty when the answer had none. */
data class Song(val title: String, val artist: String, val album: String = "", val url: String = "") {
    /** The words a web or video search looks for. */
    val query: String get() = listOf(title, artist).filter { it.isNotBlank() }.joinToString(" ")

    /** The song in one line, as the history keeps it. */
    val label: String get() = listOf(artist, title).filter { it.isNotBlank() }.joinToString(" – ")
}

/**
 * The request and answer of Shazam's song lookup, as SongRec and Audile use it. It is not a
 * published API, so [parse] refuses an answer it does not recognise instead of calling it
 * "no match". The request carries the fingerprint and the time, and no location.
 */
object ShazamLookup {
    /** [first] and [second] are random UUIDs, new for every request. */
    fun url(first: String, second: String): String =
        "https://amp.shazam.com/discovery/v5/en/US/web/-/tag/${first.uppercase()}/$second" +
            "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"

    /** The body for a fingerprint [uri] of [samples] samples at [ShazamSignature.SAMPLE_RATE], sent at [now]. */
    fun body(uri: String, samples: Int, now: Long): String {
        // The address is base64 behind a fixed prefix: nothing in it needs escaping.
        val millis = samples * 1_000L / ShazamSignature.SAMPLE_RATE
        return """{"signature":{"samplems":$millis,"timestamp":$now,"uri":"$uri"},"timestamp":$now,"timezone":"UTC"}"""
    }

    /** The song in [json], or null for no match; throws [IllegalArgumentException] for anything else. */
    fun parse(json: String): Song? {
        val root = MiniJson.parse(json) as? Map<*, *> ?: throw IllegalArgumentException("not an object")
        val track = root["track"] as? Map<*, *>
        if (track == null) {
            require(root["matches"] is List<*>) { "neither a song nor a list of matches" }
            return null
        }
        val title = text(track["title"])
        require(title.isNotEmpty()) { "a song without a title" }
        return Song(title, text(track["subtitle"]), album(track), text(track["url"]).takeIf(::isShazamPage).orEmpty())
    }

    private fun album(track: Map<*, *>): String {
        for (section in track["sections"] as? List<*> ?: return "") {
            for (row in (section as? Map<*, *>)?.get("metadata") as? List<*> ?: continue) {
                val fields = row as? Map<*, *> ?: continue
                if (fields["title"] == "Album") return text(fields["text"])
            }
        }
        return ""
    }

    private fun text(value: Any?) = (value as? String)?.trim().orEmpty()

    /** The answer's link is opened in the browser: only Shazam's own pages. */
    private fun isShazamPage(url: String) = url.startsWith("https://www.shazam.com/")
}
