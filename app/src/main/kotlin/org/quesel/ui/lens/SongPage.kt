package org.quesel.ui.lens

import android.net.Uri
import org.quesel.Prefs
import org.quesel.core.audio.Song
import org.quesel.runSafely

/** Whether a found song's page opens in the panel instead of the browser. */
internal val Prefs.songInPanel: Boolean get() = runSafely { sp.getBoolean("song_in_panel", false) }.getOrDefault(false)

/** A search for the song on YouTube. */
internal val Song.videoSearch: String get() = "https://www.youtube.com/results?search_query=" + Uri.encode(query)

/** The page about this song: Shazam's own, or the video search for a song without one. */
internal val Song.page: String get() = url.ifEmpty { videoSearch }
