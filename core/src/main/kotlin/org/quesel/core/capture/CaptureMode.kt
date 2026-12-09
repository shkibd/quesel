package org.quesel.core.capture

/**
 * What the overlay does when it opens. [pref] is the persisted value of the `on_activate`,
 * `tile_<n>_action` and `trig_<id>_mode` settings; the strings on disk stay as they were.
 *
 * An unknown, empty or missing stored value falls back to [DEFAULT] (use the overlay's start
 * mode), never to a mode that reads the screen or turns on a network feature.
 */
enum class CaptureMode(val pref: String) {
    DEFAULT("default"),
    SELECT("select"),
    TEXT("text"),
    TRANSLATE("translate"),
    ;

    companion object {
        /** The mode [pref] names, or null when the value is not a known mode. */
        fun of(pref: String?): CaptureMode? = entries.firstOrNull { it.pref == pref }
    }
}

/** A Quick Settings tile / bubble-menu action: the same modes, without [CaptureMode.DEFAULT]. */
enum class TileAction(val id: String, val mode: CaptureMode) {
    SELECT("select", CaptureMode.SELECT),
    TEXT("text", CaptureMode.TEXT),
    TRANSLATE("translate", CaptureMode.TRANSLATE),
    ;

    companion object {
        /** The action [id] names, or null when this build does not know it. */
        fun of(id: String?): TileAction? = entries.firstOrNull { it.id == id }
    }
}
