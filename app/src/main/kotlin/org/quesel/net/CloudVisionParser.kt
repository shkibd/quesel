package org.quesel.net

import org.quesel.App
import org.quesel.R
import org.quesel.core.net.CloudVisionRead
import org.quesel.core.ocr.Quad
import org.quesel.core.ocr.TextLine
import java.io.IOException

/** Turns a Cloud Vision `TEXT_DETECTION` answer into the screen reader's [TextLine]s. */
internal object CloudVisionParser {
    /**
     * Parses and validates the answer in one MiniJson walk. Throws for an answer that must be
     * requested again: a per-image error, a missing or empty `responses` list, or JSON the parser
     * cannot walk. A valid answer without text passes and stays cacheable. The boxes are in the
     * coordinates of the image sent, not of the frame it came from ([toFrame] maps them).
     */
    fun read(json: String): List<TextLine> = when (val answer = CloudVisionRead.parse(json)) {
        is CloudVisionRead.Text -> answer.lines
        CloudVisionRead.Empty -> throw IOException(App.instance.getString(R.string.ov_cloud_vision_empty))
        is CloudVisionRead.Malformed -> throw IOException(App.instance.getString(R.string.net_cloud_vision_error, answer.reason))
        is CloudVisionRead.ImageError -> throw IOException(App.instance.getString(R.string.net_cloud_vision_error, answer.message))
    }

    /**
     * Maps image-space boxes onto the frame. [scale] is the shrink factor of the uploaded JPEG
     * and [dx]/[dy] offset a cropped region; character positions are fractions of the line, so
     * the same array is valid before and after the transform.
     */
    fun toFrame(lines: List<TextLine>, scale: Float, dx: Float, dy: Float): List<TextLine> {
        if (scale == 1f && dx == 0f && dy == 0f) return lines
        return lines.map { line ->
            val xs = FloatArray(4) { dx + line.quad.xs[it] * scale }
            val ys = FloatArray(4) { dy + line.quad.ys[it] * scale }
            TextLine(line.text, Quad(xs, ys), line.confidence, line.charPos, line.paragraph)
        }
    }
}
