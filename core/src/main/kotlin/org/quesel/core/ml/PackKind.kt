package org.quesel.core.ml

/**
 * What a model pack is for; [id] is the `kind` field of the catalogue in `assets/models.json`.
 * An id this build does not know is null (such a pack is not offered); a known pack is never
 * guessed into another kind, because its files and UI depend on it.
 */
enum class PackKind(val id: String) {
    MT("mt"),
    OCR_DET("ocr-det"),
    OCR_DET_V6("ocr-det-v6"),
    OCR_REC("ocr-rec"),
    OCR_REC_V6("ocr-rec-v6"),
    VISION("vision"),
    ;

    /** A text recognition pack: the detector or one script's recognizer. */
    val ocr get() = this == OCR_DET || this == OCR_DET_V6 || this == OCR_REC || this == OCR_REC_V6

    companion object {
        /** The kind [id] names, or null for an unknown kind. */
        fun of(id: String?): PackKind? = entries.firstOrNull { it.id == id }
    }
}
