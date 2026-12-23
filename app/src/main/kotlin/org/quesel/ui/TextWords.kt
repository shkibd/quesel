package org.quesel.ui

import android.graphics.RectF
import org.quesel.core.ocr.OcrTextWords
import org.quesel.core.ocr.TextLine

/** The words of [lines] as the overlay selects them, in reading order; the splitting is [OcrTextWords]'s. */
fun textWordsOf(lines: List<TextLine>): List<LensView.Word> =
    OcrTextWords.words(lines).map { LensView.Word(RectF(it.left, it.top, it.right, it.bottom), it.text, it.line, it.turned) }
