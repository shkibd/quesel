package org.quesel.ui

import org.quesel.core.ocr.Paragraphs
import org.quesel.core.ocr.TextLayout
import org.quesel.core.ocr.TextLine

/**
 * The whole screen as one text: blocks in reading order, each joined into a paragraph, with a
 * blank line between blocks.
 */
object ScreenTranscription {
    fun text(lines: List<TextLine>): String =
        TextLayout.groupBlocks(lines)
            .map { Paragraphs.paragraph(it.lines) }
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
}
