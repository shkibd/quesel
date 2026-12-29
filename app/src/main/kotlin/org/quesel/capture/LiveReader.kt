package org.quesel.capture

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.core.geom.Box
import org.quesel.core.live.Alongside
import org.quesel.core.live.Areas
import org.quesel.core.live.LiveScreen
import org.quesel.core.live.Luma
import org.quesel.core.live.ScreenChange
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.SecurePane
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine
import org.quesel.core.queselocr.QueselOcrBridge
import org.quesel.core.settings.OcrEngine
import org.quesel.ml.LocalOcr
import org.quesel.ml.NeedsModelException
import org.quesel.net.Translation
import org.quesel.runSafely
import org.quesel.ui.LensView
import org.quesel.ui.OverlayStyle

/**
 * A text of the live screen: how it is drawn ([look], in the pixels of the picture it was read in),
 * and its translation, if it needs one. [page] is that picture, small: what the translation covers.
 */
internal class LiveText(val look: LensView.Overlay, val source: String, val text: String?, val page: Luma) {
    /** [look] at the size it was last drawn at, with its layout; main thread only ([LiveFrame.item]). */
    var placed: LensView.Overlay? = null
    var scaleX = 0f
    var scaleY = 0f
}

/**
 * Reads and translates the new parts of one frame on the device: first the text the app itself
 * reports there, which takes a moment, then with OCR what is left. Off the main thread.
 */
internal class LiveReader(private val svc: EdgeService, private val lacks: (NeedsModelException) -> Unit) {
    class Page(val frame: LiveFrame, val change: ScreenChange, val job: LiveScreen.Job, val context: List<String>, val source: String?)

    /**
     * [found] gets the texts as they are translated, on the main thread. False when the screen
     * [moved] before the app's text could be read: its places would not fit the picture.
     */
    fun read(p: Page, moved: () -> Boolean, cancelled: () -> Boolean, found: (List<LiveScreen.Block<LiveText>>) -> Unit): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        val f = p.frame
        val areas = p.job.areas.map { it.scaled() }
        val app = if (Prefs.appText) appLines(p, areas) else emptyList()
        val t2 = SystemClock.elapsedRealtime()
        if (moved()) return false
        if (cancelled()) return true
        val known = p.job.known.map { it.scaled() }
        fun new(l: TextLine): Boolean {
            val b = l.quad.box()
            return areas.any { it.contains(b.centerX, b.centerY, 4f) } && known.none { Areas.covered(b, it) > 0.5f }
        }
        var missing: NeedsModelException? = null
        val texts = ArrayList(p.context)
        // The reading goes on while what was read is translated.
        val translating = Alongside(App.work)
        fun show(lines: List<TextLine>) {
            val good = lines.filter { worthwhile(it) }
            if (good.isEmpty()) return
            val context = texts.toList()
            texts += good.map { it.text }
            translating.add { try { translate(p, good, context, cancelled, found) } catch (e: NeedsModelException) { if (e.language != null) lacks(e) else missing = e } }
        }
        val fresh = app.filter(::new)
        // A title bar alone says little about its language: it waits for the rest of the page.
        val early = letters(fresh.map { it.text }) >= ENOUGH
        if (early) show(fresh)
        val seen = (app.map { it.quad.box() } + known).map { Box(it.left / Luma.SCALE, it.top / Luma.SCALE, it.right / Luma.SCALE, it.bottom / Luma.SCALE) }
        val t1 = SystemClock.elapsedRealtime()
        val left = Areas.packed(p.change.inkIn(p.job.areas, seen, plain = app.isNotEmpty()))
        val gaps = left.flatMap { p.change.bands(it, BAND) }
        var lines = 0
        var held = if (early) emptyList() else fresh
        try { for ((n, a) in gaps.withIndex()) {
            if (cancelled()) break
            val at = a.scaled().let { Rect((it.left - PAD).toInt(), (it.top - PAD).toInt(), (it.right + PAD).toInt(), (it.bottom + PAD).toInt()) }
            if (at.intersect(0, 0, f.img.width, f.img.height) && at.width() >= LEAST && at.height() >= LEAST) {
                val read = LocalOcr.run(cut(f.img, at), OCR_SIDE, skip = { q -> val b = q.box(); known.any { Areas.covered(Box(b.left + at.left, b.top + at.top, b.right + at.left, b.bottom + at.top), it) > 0.5f } },
                    cancelled = cancelled, purge = false).map { l ->
                    TextLine(l.text, Quad(FloatArray(4) { l.quad.xs[it] + at.left }, FloatArray(4) { l.quad.ys[it] + at.top }), l.confidence, l.charPos, l.paragraph)
                }
                lines += read.size
                held = held + ScreenText.merge(app, read).drop(app.size)
            }
            // What is read is shown while the rest is read, once there is enough of it to tell its language.
            if (n < gaps.lastIndex && letters(texts) + letters(held.map { it.text }) >= ENOUGH) {
                // A paragraph that reaches the cut may go on below it: it waits for its other lines.
                val (open, whole) = if (gaps[n + 1].top != a.bottom) emptyList<TextLine>() to held else reaching(held, a.bottom * Luma.SCALE)
                show(whole); held = open
            }
        } } catch (e: Exception) {
            // The picture must stay until nobody looks at it any more; this failure counts, not a later one.
            runSafely { translating.finish() }
            throw e
        }
        if (BuildConfig.DEBUG) Log.d("Quesel", "live: app text ${app.size} lines ${t2 - t0} ms; OCR of ${gaps.size} places ${SystemClock.elapsedRealtime() - t1} ms, $lines lines")
        if (!cancelled()) show(held)
        translating.finish()
        if (cancelled()) return true
        missing?.let { throw it }
        return true
    }

    /** [lines] of the blocks that end at [cut], and the other ones. */
    private fun reaching(lines: List<TextLine>, cut: Float): Pair<List<TextLine>, List<TextLine>> {
        val open = TextLayout.groupBlocks(lines).filter { b -> b.lines.maxOf { it.quad.bounds()[3] } > cut - b.lines.maxOf { it.quad.height() } * NEAR }.flatMap { it.lines }
        return open to lines.filter { l -> open.none { it === l } }
    }

    /** What the app says is written in [areas], in the picture's pixels. */
    private fun appLines(p: Page, areas: List<Box>): List<TextLine> {
        val f = p.frame; val m = svc.resources.displayMetrics
        val (top, bottom) = systemBarInsets(svc)
        fun box(r: Rect) = Box(f.x(r.left.toFloat()), f.y(r.top.toFloat()), f.x(r.right.toFloat()), f.y(r.bottom.toFloat()))
        ScreenTextReader.forgetOldTree(svc)
        val all = ScreenTextReader.read(svc, m.widthPixels, m.heightPixels, top, bottom, wanted = { r -> val b = box(r); areas.any { overlap(it, b) } }) { true }
        // A window that blocks screenshots is black in the picture, and its text is not for us.
        val read = if (f.window) all.only(f.bounds) else all.without(SecurePane.blackedOut(f.img, f.img.width.toFloat() / f.bounds.width(), all.windows))
        val (dx, dy) = f.x(0f) to f.y(0f)
        return read.on(f.img, f.x(1f) - dx, f.y(1f) - dy, dx, dy).solid.map { l -> TextLine(l.text, Quad(FloatArray(4) { f.x(l.quad.xs[it]) }, FloatArray(4) { f.y(l.quad.ys[it]) }), l.confidence, l.charPos, l.paragraph) }
    }

    /** Icons and textures read as a letter or two; there is nothing to translate in those. */
    private fun worthwhile(l: TextLine) = l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2

    private fun translate(p: Page, lines: List<TextLine>, context: List<String>, cancelled: () -> Boolean,
                          found: (List<LiveScreen.Block<LiveText>>) -> Unit) {
        val img = p.frame.img
        val blocks = OverlayStyle.blocks(img, lines)
        val texts = blocks.map { Paragraphs.paragraph(it.lines) }
        val looks = blocks.map { OverlayStyle.overlayFor(img, it, "") }
        fun block(i: Int, text: String?): LiveScreen.Block<LiveText> {
            val r = looks[i].rect
            return LiveScreen.Block(Box(r.left / Luma.SCALE, r.top / Luma.SCALE, r.right / Luma.SCALE, r.bottom / Luma.SCALE),
                looks[i].lineH / Luma.SCALE, LiveText(looks[i], texts[i], text?.takeIf { it != texts[i] }, p.frame.sight.luma))
        }
        val told = BooleanArray(texts.size)
        val ready = ArrayList<LiveScreen.Block<LiveText>>()
        // Those that finish together are drawn together.
        fun tell(b: LiveScreen.Block<LiveText>) {
            val first = synchronized(ready) { ready += b; ready.size == 1 }
            if (first) App.main.post { found(synchronized(ready) { ready.toList().also { ready.clear() } }) }
        }
        try {
            Translation.translate(texts, engine = "local", source = p.source, context = context, cancelled = cancelled,
                each = { i, t -> told[i] = true; tell(block(i, t)) }, lacks = { e, left -> if (letters(left.map { texts[it] }) >= WORTH) lacks(e) })
        } catch (e: NeedsModelException) {
            // A name or two taken for another language is no reason to ask for its model.
            if (letters(texts.filterIndexed { i, _ -> !told[i] }) > letters(texts) * SOME) throw e
        } finally {
            // Text that is in the right language already, or cannot be translated, need not be read again either.
            if (!cancelled()) for (i in texts.indices) if (!told[i]) tell(block(i, null))
        }
    }

    private fun letters(texts: List<String>) = texts.sumOf { t -> t.count { it.isLetter() } }

    /** [r] of [img], with plain space to its right or below where that keeps the reader from enlarging it. */
    private fun cut(img: ArgbImage, r: Rect): ArgbImage {
        if (r.width() == img.width && r.height() == img.height) return img
        val (w, h) = if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) QueselOcrBridge.asScreen(r.width(), r.height(), Prefs.ocrSpeed) else r.width() to r.height()
        val out = IntArray(w * h)
        if (w > r.width() || h > r.height()) out.fill(img.pixels[r.top * img.width + r.right - 1])
        for (y in 0 until r.height()) System.arraycopy(img.pixels, (r.top + y) * img.width + r.left, out, y * w, r.width())
        return ArgbImage(w, h, out)
    }

    private fun Box.scaled() = Box(left * Luma.SCALE, top * Luma.SCALE, right * Luma.SCALE, bottom * Luma.SCALE)
    private fun Quad.box() = bounds().let { Box(it[0], it[1], it[2], it[3]) }
    private fun overlap(a: Box, b: Box) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private companion object {
        const val OCR_SIDE = 1280
        /** Letters need some of their background around them to be found. */
        const val PAD = 10f
        const val LEAST = 16
        /** The screen is read in parts about this high, in [Luma]'s pixels: about a third of it. */
        const val BAND = 200f
        /** Lines of a paragraph are no further apart than this many times their height. */
        const val NEAR = 1.5f
        /** So many letters tell the language of a page. */
        const val ENOUGH = 80
        /** A sentence in a language without a model is worth a word; a name or a caption may be misread. */
        const val WORTH = 40
        /** The share of a page's letters in a language without a model that is worth a word. */
        const val SOME = 0.3f
    }
}
