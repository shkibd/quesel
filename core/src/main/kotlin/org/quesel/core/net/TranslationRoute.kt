package org.quesel.core.net

/**
 * The engine a translation run uses: the latest explicit choice from the "Translate with" chips,
 * or the On device / Online switch when the setting shows it, or the settings' own chain (null).
 *
 * A source switch drops the chip pick. The switch is the later and coarser decision, so a target
 * language change after it must not bring the old pick back.
 */
class TranslationRoute {
    /** The translator chosen from the chips; null when no explicit choice stands. */
    var picked: String? = null
        private set

    /** Remembers a chip pick; it wins until the source switch. */
    fun pick(engine: String?) { picked = engine }

    /** The On device / Online switch was flipped: its route now decides, not an earlier pick. */
    fun sourceSwitched() { picked = null }

    /**
     * The engine for a run. [switchShown] is the source-switch setting and [online] its state;
     * [preferred] is the configured online engine, [ready] the translators that can run now.
     * Null means the settings' own engine chain decides (the switch is hidden, or Online has no
     * translator set up; the caller decides which and reports it).
     */
    fun engine(switchShown: Boolean, online: Boolean, preferred: String?, ready: List<String>): String? =
        picked ?: switch(switchShown, online, preferred, ready)

    companion object {
        const val LOCAL = "local"

        /** The switch's own route: On device, Online's preferred ready engine, or the settings. */
        fun switch(switchShown: Boolean, online: Boolean, preferred: String?, ready: List<String>): String? {
            if (!switchShown) return null
            if (!online) return LOCAL
            return preferred?.takeIf { it != LOCAL && it in ready } ?: ready.firstOrNull { it != LOCAL }
        }
    }
}
