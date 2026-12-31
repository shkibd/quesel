package org.quesel.core.queselocr

/**
 * A piece of the Quesel OCR model set that can be left out: the engine reads on without a model it
 * does not find, with the reader for Latin and Chinese. [folders] are its model folders under
 * `models/`, the reader first; [languages] are the languages written in it. A folder that no part
 * names belongs to the set itself, so a model a later release adds is never forgotten.
 */
enum class QueselOcrPart(val id: String, val folders: List<String>, val languages: Set<String> = emptySet()) {
    PHOTOS("photos", listOf("v6_small_det_fg")),
    SIDEWAYS("sideways", listOf("v6_small_rec_side_v3")),
    ARABIC("arabic", listOf("v5_packs_ip/ocr-arabic", "arx113_rec_v2", "ckb28_rec", "lex_ar_v1", "lex_ckb_v1"),
        setOf("ar", "fa", "ur", "ug", "ckb", "ps", "sd")),
    ARMENIAN("armenian", listOf("tess/armenian"), setOf("hy")),
    BENGALI("bengali", listOf("tess/bengali"), setOf("bn", "as")),
    CYRILLIC("cyrillic", listOf("cyrd_rec_v2"), setOf("ru", "uk", "be", "bg", "mk", "sr", "kk", "ky", "mn", "tg")),
    DEVANAGARI("devanagari", listOf("v5_packs_ip/ocr-devanagari", "tess_devanagari"), setOf("hi", "mr", "ne")),
    ETHIOPIC("ethiopic", listOf("tess_int/ethiopic"), setOf("am", "ti")),
    GEORGIAN("georgian", listOf("tess/georgian"), setOf("ka")),
    GREEK("greek", listOf("v5_packs_ip/ocr-greek"), setOf("el")),
    GUJARATI("gujarati", listOf("tess_int/gujarati"), setOf("gu")),
    GURMUKHI("gurmukhi", listOf("tess_int/gurmukhi"), setOf("pa")),
    HEBREW("hebrew", listOf("tess/hebrew"), setOf("he", "yi")),
    KANNADA("kannada", listOf("tess_int/kannada"), setOf("kn")),
    KHMER("khmer", listOf("tess_int/khmer"), setOf("km")),
    KOREAN("korean", listOf("v5_packs_ip/ocr-korean"), setOf("ko")),
    LAO("lao", listOf("tess_int/lao"), setOf("lo")),
    MALAYALAM("malayalam", listOf("tess_int/malayalam"), setOf("ml")),
    MYANMAR("myanmar", listOf("tess/myanmar"), setOf("my")),
    ODIA("oriya", listOf("tess/oriya"), setOf("or")),
    SINHALA("sinhala", listOf("tess_int/sinhala"), setOf("si")),
    TAMIL("tamil", listOf("tess/tamil"), setOf("ta")),
    TELUGU("telugu", listOf("tess_int/telugu"), setOf("te")),
    THAI("thai", listOf("v5_packs_ip/ocr-thai"), setOf("th")),
    TIBETAN("tibetan", listOf("tess/tibetan"), setOf("bo", "dz")),
    ;

    /** Reads a script; the others help with pictures of a kind. */
    val isScript: Boolean get() = languages.isNotEmpty()

    /** Whether the archive that unpacks into [folder] (as the release lists it) is one of this part's. */
    fun owns(folder: String): Boolean = folder.removePrefix("models/") in folders

    companion object {
        /** The part [id] names, or null for one this version does not know. */
        fun of(id: String?): QueselOcrPart? = entries.firstOrNull { it.id == id }

        /** The known parts among [ids]; unknown ones are dropped. */
        fun known(ids: Iterable<String>): Set<QueselOcrPart> = ids.mapNotNullTo(LinkedHashSet(), ::of)

        /** The scripts [languages] are written in. */
        fun of(languages: Collection<String>): Set<QueselOcrPart> =
            entries.filterTo(LinkedHashSet()) { p -> languages.any { it in p.languages } }

        /** What to start with: photos and every script. The user leaves out what they never meet. */
        val suggested: Set<QueselOcrPart> = entries.filterTo(LinkedHashSet()) { it == PHOTOS || it.isScript }

        /**
         * The scripts to offer after a run that read lines with these [confidences]. The engine asks
         * for a reader it does not have as soon as one line, or a logo, looks like that script,
         * so this alone is no reason: the reading must also have come out empty or poor.
         */
        fun needed(missing: Collection<String>, confidences: List<Float>): Set<QueselOcrPart> {
            val scripts = scriptsOf(missing)
            return when {
                confidences.isEmpty() -> scripts.takeIf { it.size <= 2 }.orEmpty()
                scripts.size == 1 && confidences.average() < POOR -> scripts
                else -> emptySet()
            }
        }

        /** Text read with the wrong script's reader averages 0.76 to 0.90, printed text of its own 0.95 and more. */
        private const val POOR = 0.93

        /** The scripts whose reader is among the [missing] model folders an engine run reports. */
        fun scriptsOf(missing: Collection<String>): Set<QueselOcrPart> =
            entries.filterTo(LinkedHashSet()) { it.isScript && it.folders.first() in missing }
    }
}
