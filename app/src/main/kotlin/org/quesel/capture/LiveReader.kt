package org.quesel.capture

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.core.geom.Box
import org.quesel.core.live.Areas
import org.quesel.core.live.LiveScreen
import org.quesel.core.live.Luma
import org.quesel.core.live.ScreenChange
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.SecurePane
import org.quesel.core.ocr.TextLine
import org.quesel.ml.LocalOcr
import org.quesel.ml.NeedsModelException
import org.quesel.net.Translation
import org.quesel.ui.LensView
import org.quesel.ui.OverlayStyle

/** A text of the live screen: how it is drawn ([look], in the pixels of the picture it was read in), and its translation, if it needs one. */
internal class LiveText(val look: LensView.Overlay, val source: String, val text: String?)

/**
 * Reads and translates the new parts of one frame on the device: first the text the app itself
 * reports there, which takes a moment, then with OCR what is left. Off the main thread.
 */
internal class LiveReader(private val svc: EdgeService) {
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
        fun show(lines: List<TextLine>) {
            try { translate(p, lines.filter { worthwhile(it) }, texts, cancelled, found) } catch (e: NeedsModelException) { missing = e }
        }
        show(app.filter(::new))
        val seen = (app.map { it.quad.box() } + known).map { Box(it.left / Luma.SCALE, it.top / Luma.SCALE, it.right / Luma.SCALE, it.bottom / Luma.SCALE) }
        val t1 = SystemClock.elapsedRealtime()
        val left = Areas.packed(p.change.inkIn(p.job.areas, seen, plain = app.isNotEmpty()))
        val read = ArrayList<TextLine>()
        for (a in left) {
            if (cancelled()) return true
            val at = a.scaled().let { Rect((it.left - PAD).toInt(), (it.top - PAD).toInt(), (it.right + PAD).toInt(), (it.bottom + PAD).toInt()) }
            if (!at.intersect(0, 0, f.img.width, f.img.height) || at.width() < LEAST || at.height() < LEAST) continue
            read += LocalOcr.run(cut(f.img, at), OCR_SIDE, skip = { q -> val b = q.box(); known.any { Areas.covered(Box(b.left + at.left, b.top + at.top, b.right + at.left, b.bottom + at.top), it) > 0.5f } },
                cancelled = cancelled, purge = false).map { l ->
                TextLine(l.text, Quad(FloatArray(4) { l.quad.xs[it] + at.left }, FloatArray(4) { l.quad.ys[it] + at.top }), l.confidence, l.charPos, l.paragraph)
            }
        }
        if (BuildConfig.DEBUG) Log.d("Quesel", "live: app text ${app.size} lines ${t2 - t0} ms, translated ${t1 - t2} ms; OCR of ${left.size} places ${SystemClock.elapsedRealtime() - t1} ms, ${read.size} lines")
        if (cancelled()) return true
        show(ScreenText.merge(app, read).drop(app.size))
        missing?.let { throw it }
        return true
    }

    /** What the app says is written in [areas], in the picture's pixels. */
    private fun appLines(p: Page, areas: List<Box>): List<TextLine> {
        val f = p.frame; val m = svc.resources.displayMetrics
        val (top, bottom) = systemBarInsets(svc)
        fun box(r: Rect) = Box(f.x(r.left.toFloat()), f.y(r.top.toFloat()), f.x(r.right.toFloat()), f.y(r.bottom.toFloat()))
        val all = ScreenTextReader.read(svc, m.widthPixels, m.heightPixels, top, bottom, wanted = { r -> val b = box(r); areas.any { overlap(it, b) } }) { true }
        // A window that blocks screenshots is black in the picture, and its text is not for us.
        val read = if (f.window) all.only(f.bounds) else all.without(SecurePane.blackedOut(f.img, f.img.width.toFloat() / f.bounds.width(), all.windows))
        return read.solid.map { l -> TextLine(l.text, Quad(FloatArray(4) { f.x(l.quad.xs[it]) }, FloatArray(4) { f.y(l.quad.ys[it]) }), l.confidence, l.charPos, l.paragraph) }
    }

    /** Icons and textures read as a letter or two; there is nothing to translate in those. */
    private fun worthwhile(l: TextLine) = l.confidence >= 0.5f && l.text.count { it.isLetter() } >= 2

    private fun translate(p: Page, lines: List<TextLine>, context: MutableList<String>, cancelled: () -> Boolean,
                          found: (List<LiveScreen.Block<LiveText>>) -> Unit) {
        if (lines.isEmpty()) return
        val img = p.frame.img
        val blocks = OverlayStyle.blocks(img, lines)
        val texts = blocks.map { Paragraphs.paragraph(it.lines) }
        val looks = blocks.map { OverlayStyle.overlayFor(img, it, "") }
        fun block(i: Int, text: String?): LiveScreen.Block<LiveText> {
            val r = looks[i].rect
            return LiveScreen.Block(Box(r.left / Luma.SCALE, r.top / Luma.SCALE, r.right / Luma.SCALE, r.bottom / Luma.SCALE),
                looks[i].lineH / Luma.SCALE, LiveText(looks[i], texts[i], text?.takeIf { it != texts[i] }))
        }
        val told = BooleanArray(texts.size)
        val ready = ArrayList<LiveScreen.Block<LiveText>>()
        // Those that finish together are drawn together.
        fun tell(b: LiveScreen.Block<LiveText>) {
            val first = synchronized(ready) { ready += b; ready.size == 1 }
            if (first) App.main.post { found(synchronized(ready) { ready.toList().also { ready.clear() } }) }
        }
        try {
            Translation.translate(texts, engine = "local", source = p.source, context = context.toList(), cancelled = cancelled,
                each = { i, t -> told[i] = true; tell(block(i, t)) })
        } finally {
            // Text that is in the right language already, or cannot be translated, need not be read again either.
            if (!cancelled()) for (i in texts.indices) if (!told[i]) tell(block(i, null))
            context += texts
        }
    }

    private fun cut(img: ArgbImage, r: Rect): ArgbImage {
        if (r.width() == img.width && r.height() == img.height) return img
        val out = IntArray(r.width() * r.height())
        for (y in 0 until r.height()) System.arraycopy(img.pixels, (r.top + y) * img.width + r.left, out, y * r.width(), r.width())
        return ArgbImage(r.width(), r.height(), out)
    }

    private fun Box.scaled() = Box(left * Luma.SCALE, top * Luma.SCALE, right * Luma.SCALE, bottom * Luma.SCALE)
    private fun Quad.box() = bounds().let { Box(it[0], it[1], it[2], it[3]) }
    private fun overlap(a: Box, b: Box) = a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom

    private companion object {
        const val OCR_SIDE = 1280
        /** Letters need some of their background around them to be found. */
        const val PAD = 10f
        const val LEAST = 16
    }
}
