package org.quesel.net

import org.quesel.App
import org.quesel.R
import org.quesel.core.audio.Level
import org.quesel.core.audio.ShazamLookup
import org.quesel.core.audio.ShazamSignature
import org.quesel.core.audio.Song
import org.quesel.core.net.Feature
import org.quesel.runSafely
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException

/**
 * Names the song in a recording with Shazam's unofficial lookup. The fingerprint is made here;
 * the recording itself is not sent. One call is one request: a refusal is reported, never retried
 * behind the user's back.
 */
object SongLookup {
    /** The song in [samples] (mono, [ShazamSignature.SAMPLE_RATE]), or null when nothing matched. */
    fun find(samples: ShortArray, cancellation: Cancellation): Song? {
        Net.check(Feature.SOUND)
        val uri = ShazamSignature.uri(Level.raised(samples))
        val body = ShazamLookup.body(uri, samples.size, System.currentTimeMillis()).toByteArray()
        if (cancellation.isCancelled()) throw CancellationException("sound search superseded")
        val r = Net.request(Feature.SOUND, ShazamLookup.url(UUID.randomUUID().toString(), UUID.randomUUID().toString()),
            "POST", body = body, contentType = "application/json")
        if (r.code == 429) throw IOException(App.instance.getString(R.string.net_shazam_busy))
        if (r.code != 200) throw IOException(App.instance.getString(R.string.net_shazam_refused, r.code))
        return runSafely { ShazamLookup.parse(r.text) }
            .getOrElse { throw IOException(App.instance.getString(R.string.net_shazam_changed), it) }
    }
}
