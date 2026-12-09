package org.quesel.core.ocr

/** Joins wrapped OCR lines into the sentence stream a translator sees. */
object Paragraphs {
    fun paragraph(lines: List<TextLine>): String {
        val sb = StringBuilder()
        for (l in lines) {
            val t = l.text.trim()
            if (t.isEmpty()) continue
            if (sb.isEmpty()) { sb.append(t); continue }
            if (sb.endsWith("-") && t.firstOrNull()?.isLowerCase() == true) sb.setLength(sb.length - 1) else sb.append(' ')
            sb.append(t)
        }
        return sb.toString()
    }
}
