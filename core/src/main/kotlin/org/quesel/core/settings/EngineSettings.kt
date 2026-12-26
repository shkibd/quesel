package org.quesel.core.settings

/**
 * Acceleration backend of the ONNX Runtime engine; [wire] is the `accel` setting.
 * A stored value this build does not know falls back to [CPU] (see `Prefs.accel`).
 */
enum class Accel(val wire: String) {
    CPU("cpu"),
    XNNPACK("xnnpack"),
    NNAPI("nnapi"),
    ;

    companion object {
        /** The backend [wire] names, or null for an unknown value. */
        fun of(wire: String?): Accel? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * On-device text recognition engine; [wire] is the `ocr_engine` setting. Classic runs the
 * PP-OCR detector/recognizer pipeline, Quesel OCR the C++ engine (its own model folder). A stored
 * value this build does not know falls back to [QUESEL_OCR], which new installs start with.
 */
enum class OcrEngine(val wire: String) {
    CLASSIC("classic"),
    QUESEL_OCR("quesel-ocr"),
    ;

    companion object {
        /** What test builds before 2026-12-23 stored for [QUESEL_OCR]. */
        const val OLD_QUESEL_OCR = "ocr6t"

        /** The engine [wire] names, or null for an unknown value. */
        fun of(wire: String?): OcrEngine? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * On-device text recognition speed; [wire] is the `ocr_speed` setting: which detector and
 * recognizer the models page downloads and [org.quesel.ml.LocalOcr] runs.
 * A stored value this build does not know falls back to [BALANCED].
 */
enum class OcrSpeed(val wire: String) {
    FAST("fast"),
    BALANCED("balanced"),
    ACCURATE("accurate"),
    ;

    companion object {
        /** The speed [wire] names, or null for an unknown value. */
        fun of(wire: String?): OcrSpeed? = entries.firstOrNull { it.wire == wire }
    }
}
