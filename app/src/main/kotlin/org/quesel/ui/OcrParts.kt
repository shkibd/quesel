package org.quesel.ui

import android.content.Context
import androidx.annotation.StringRes
import org.quesel.R
import org.quesel.core.queselocr.QueselOcrPart

/** What the parts of the Quesel OCR model set are called; null is the set itself. */
internal object OcrParts {
    fun title(c: Context, part: QueselOcrPart?): String = c.getString(name(part))

    @StringRes private fun name(part: QueselOcrPart?): Int = when (part) {
        null -> R.string.set_ocr_part_base
        QueselOcrPart.PHOTOS -> R.string.set_ocr_part_photos
        QueselOcrPart.SIDEWAYS -> R.string.set_ocr_part_sideways
        QueselOcrPart.ARABIC -> R.string.set_ocr_part_arabic
        QueselOcrPart.ARMENIAN -> R.string.set_ocr_part_armenian
        QueselOcrPart.BENGALI -> R.string.set_ocr_part_bengali
        QueselOcrPart.CYRILLIC -> R.string.set_ocr_part_cyrillic
        QueselOcrPart.DEVANAGARI -> R.string.set_ocr_part_devanagari
        QueselOcrPart.ETHIOPIC -> R.string.set_ocr_part_ethiopic
        QueselOcrPart.GEORGIAN -> R.string.set_ocr_part_georgian
        QueselOcrPart.GREEK -> R.string.set_ocr_part_greek
        QueselOcrPart.GUJARATI -> R.string.set_ocr_part_gujarati
        QueselOcrPart.GURMUKHI -> R.string.set_ocr_part_gurmukhi
        QueselOcrPart.HEBREW -> R.string.set_ocr_part_hebrew
        QueselOcrPart.KANNADA -> R.string.set_ocr_part_kannada
        QueselOcrPart.KHMER -> R.string.set_ocr_part_khmer
        QueselOcrPart.KOREAN -> R.string.set_ocr_part_korean
        QueselOcrPart.LAO -> R.string.set_ocr_part_lao
        QueselOcrPart.MALAYALAM -> R.string.set_ocr_part_malayalam
        QueselOcrPart.MYANMAR -> R.string.set_ocr_part_myanmar
        QueselOcrPart.ODIA -> R.string.set_ocr_part_odia
        QueselOcrPart.SINHALA -> R.string.set_ocr_part_sinhala
        QueselOcrPart.TAMIL -> R.string.set_ocr_part_tamil
        QueselOcrPart.TELUGU -> R.string.set_ocr_part_telugu
        QueselOcrPart.THAI -> R.string.set_ocr_part_thai
        QueselOcrPart.TIBETAN -> R.string.set_ocr_part_tibetan
    }
}
