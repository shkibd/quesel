package org.quesel.ui.lens

import android.graphics.Rect
import android.text.format.Formatter
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.history.HistoryKind
import org.quesel.core.net.Feature
import org.quesel.core.net.ImageProvider
import org.quesel.core.net.ProviderOrder
import org.quesel.net.BlockedException
import org.quesel.net.ConsentNeeded
import org.quesel.net.Engines
import org.quesel.net.Net
import org.quesel.ui.LensActivity
import java.util.concurrent.CancellationException

/** What the overlay asks to upload: the whole frame, one region, or every enabled area. */
sealed interface ImageSearchRequest {
    data object WholeScreen : ImageSearchRequest
    data class Region(val rect: Rect) : ImageSearchRequest
    data object EnabledAreas : ImageSearchRequest

    /** The upload payload; null means nothing to send (an empty enabled-area set never means whole screen). */
    fun payload(enabled: List<Rect>): ImageSearchPayload? = when (this) {
        WholeScreen -> ImageSearchPayload.WholeScreen
        is Region -> ImageSearchPayload.Regions(listOf(rect))
        EnabledAreas -> enabled.takeIf { it.isNotEmpty() }?.let(ImageSearchPayload::Regions)
    }
}

sealed interface ImageSearchPayload {
    data object WholeScreen : ImageSearchPayload
    data class Regions(val rects: List<Rect>) : ImageSearchPayload
}

/** Reverse image search: policy, provider setup, upload and the result page. */
internal class ImageSearch(private val activity: LensActivity) {
    private val panel get() = activity.panel
    private val areas get() = activity.areas
    private val frames get() = activity.frames

    fun run(request: ImageSearchRequest, engine: String = Prefs.imageEngine, q: String = "", picked: Boolean = false) {
        panel.consent.clear()
        val payload = request.payload(areas.selected.map { Rect(it.rect) }) ?: return
        val rects = (payload as? ImageSearchPayload.Regions)?.rects.orEmpty()
        val many = rects.size > 1
        // Read when the search starts: the switch may change while this one runs.
        val objects = rects.map(areas::aloneIn)
        val owner = if (request is ImageSearchRequest.WholeScreen) null else areas.current
        if (!Net.allowed(Feature.IMAGE)) {
            activity.fail(BlockedException(activity.getString(R.string.ov_image_search_disabled))) {}
            return
        }
        val engines = Engines.imageOrder.filter { it != "custom" || Prefs.imageCustomUrl.isNotBlank() }
        panel.showWeb(ResultKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, engine) { e ->
            run(request, e, q, picked = true)
        }
        // Warm the cookie store off the main thread for the picked provider's stored consent choice.
        cookieUrl(engine)?.let { u -> org.quesel.App.io.execute { org.quesel.ui.Web.warmCookies(u) } }
        // An engine that is not set up must fail, not hand the image to the next provider.
        if (engine !in engines) {
            val name = Engines.IMAGE_NAMES[engine] ?: engine
            panel.webError(IllegalStateException(if (engine == "custom") activity.getString(R.string.ov_custom_endpoint_not_set)
                else activity.getString(R.string.ov_provider_unavailable, name))) {}
            return
        }
        // Only the next provider, only when the user left the provider to the settings and asked
        // for a fallback. A provider picked from the chips is never extended.
        val fallback = if (!picked && Prefs.imageFallbackOn) ProviderOrder.next(engines, engine) else null
        val tried = listOfNotNull(engine, fallback)
        var consentEngine: String? = null
        val what = if (many) activity.resources.getQuantityString(R.plurals.ov_areas, rects.size, rects.size) else activity.getString(R.string.ov_the_selection)
        activity.workGuarded(if (q.isBlank()) activity.getString(R.string.ov_uploading_to, what, Engines.IMAGE_NAMES[engine])
                else activity.getString(R.string.ov_searching_provider, Engines.IMAGE_NAMES[engine], what, q.take(40)), { cancellation ->
            if (cancellation.isCancelled()) throw CancellationException("image search superseded")
            val jpeg = when (payload) {
                ImageSearchPayload.WholeScreen -> frames.selectionJpeg(null)
                is ImageSearchPayload.Regions -> frames.selectionJpeg(null, payload.rects, objects)
            }
            // What the providers really put on the wire: a cached answer sends nothing.
            val sent0 = Net.sentByThisThread()
            var last: Exception? = null
            for (e in tried) {
                if (cancellation.isCancelled()) throw CancellationException("image search superseded")
                try {
                    return@workGuarded Triple(e, Engines.reverseImage(e, jpeg, org.quesel.ui.Web::cookies, org.quesel.ui.Web::storeCookies), Net.sentByThisThread() - sent0)
                } catch (x: ConsentNeeded) {
                    consentEngine = e
                    throw x
                } catch (x: BlockedException) {
                    throw x
                } catch (x: Exception) {
                    last = x
                }
            }
            throw last ?: IllegalStateException(activity.getString(R.string.ov_no_image_engine))
        }, watch = if (request is ImageSearchRequest.EnabledAreas) areas.selected else listOfNotNull(owner)) { r ->
            r.onSuccess { (e, url, size) ->
                panel.selectProvider(e)
                // A combined search has no single thumbnail; the text names the area count instead.
                val thumb = rects.singleOrNull()
                activity.recordHistory(if (q.isBlank()) HistoryKind.IMAGE else HistoryKind.IMAGE_TEXT,
                    e, if (many && q.isBlank()) activity.resources.getQuantityString(R.plurals.ov_areas, rects.size, rects.size) else q,
                    url = Engines.withQuery(e, url, q), thumb = thumb)
                activity.notify(if (q.isNotBlank() && !Engines.takesQuery(e))
                        activity.getString(R.string.ov_sent_notice_no_words, Engines.IMAGE_NAMES[e], Formatter.formatShortFileSize(activity, size), Engines.IMAGE_NAMES[e])
                    else activity.getString(R.string.ov_sent_notice, Engines.IMAGE_NAMES[e], Formatter.formatShortFileSize(activity, size)))
                if (Prefs.resultsInBrowser) { panel.closeWeb(); activity.actions.browserTab(Engines.withQuery(e, url, q)) }
                else {
                    val pageUrl = Engines.withQuery(e, url, q)
                    panel.setPage(ResultKind.IMAGE, engines.map { it to Engines.IMAGE_NAMES.getValue(it) }, e, pageUrl, owner) { x ->
                        when {
                            request is ImageSearchRequest.WholeScreen -> run(ImageSearchRequest.WholeScreen, x, q, picked = true)
                            request is ImageSearchRequest.EnabledAreas && many -> run(ImageSearchRequest.EnabledAreas, x, q, picked = true)
                            else -> owner?.let { run(ImageSearchRequest.Region(it.rect), x, q, picked = true) }
                        }
                    }
                    panel.loadWeb(pageUrl)
                }
            }.onFailure { err ->
                if (err is ConsentNeeded) {
                    // Show the provider's consent page; once the user has answered it and the page
                    // moves on, upload again to the same provider with the choice they made. The
                    // ticket dies with another search, provider, selection or page.
                    panel.consent.issue(consentEngine ?: engine, areas.current) {
                        run(request, consentEngine ?: engine, q, picked = true)
                    }
                    panel.loadWeb(err.url)
                } else panel.webError(err) { run(request, engine, q, picked) }
            }
        }
    }

    /** The page whose cookies the picked image provider uses; null when there is none to warm. */
    private fun cookieUrl(engine: String): String? = when (ImageProvider.of(engine)) {
        ImageProvider.GOOGLE -> "https://lens.google.com"
        ImageProvider.BING -> "https://www.bing.com"
        ImageProvider.YANDEX -> "https://yandex.com"
        ImageProvider.TINEYE -> "https://tineye.com"
        ImageProvider.CUSTOM -> Prefs.imageCustomUrl.takeIf { it.isNotBlank() }
        null -> null
    }
}
