package org.quesel.core.net

/**
 * A feature that may use the network. [key] is the `net_<key>` settings key and the name the
 * request code passes around, so stored settings keep their strings.
 */
enum class Feature(val key: String) {
    SEARCH("search"),
    IMAGE("image"),
    TRANSLATE("translate"),
    AI("ai"),
    MODELS("models"),
    OCR("ocr"),
    SOUND("sound"),
    ;

    companion object {
        /** The feature [key] names, or null for a name this build does not know. */
        fun of(key: String?): Feature? = entries.firstOrNull { it.key == key }
    }
}

/**
 * A feature's network policy. [wire] is the stored value (`off` / `wifi` / `any`).
 *
 * An unknown or empty value parses to null and the app uses [OFF]: a settings file with a typo
 * can make a feature unavailable, never send data the user had blocked.
 */
enum class Policy(val wire: String) {
    OFF("off"),
    WIFI("wifi"),
    ANY("any"),
    ;

    companion object {
        /** The policy [wire] names, or null for an unknown value. */
        fun of(wire: String?): Policy? = entries.firstOrNull { it.wire == wire }
    }
}
