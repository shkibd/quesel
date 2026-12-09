package org.quesel.core.verify.typed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.settings.BubbleStyle

/**
 * The type trap behind the dead bubble-style permission gate (review 23 area), kept as a
 * regression guard: the listener receives the stored String, never the enum constant, so the
 * production check must compare the wire form (`BubbleStyle.SYSTEM.wire`).
 */
class PreferenceListenerTypeVerifyTest {

    @Test
    fun aPreferenceValueStringNeverEqualsTheEnumConstant() {
        // Preference.OnPreferenceChangeListener delivers the ListPreference value: "system".
        val newValue: Any = "system"
        assertEquals("the stored wire form", "system", BubbleStyle.SYSTEM.wire)

        // Base: v != "system" -> false -> the base asked for the permission.
        assertFalse("base comparison recognises the selected style", newValue != "system")
        // The bug compared v != BubbleStyle.SYSTEM -> true, returning true and saving the style,
        // so notificationPermission.launch(...) was unreachable. Production now uses .wire.
        assertTrue("a String is never the enum constant", newValue != BubbleStyle.SYSTEM)

        // Only an actual enum value would make the head comparison false, and listeners never
        // receive one: onPreferenceChange receives the value the preference will store.
        val wrongType: Any = BubbleStyle.SYSTEM
        assertFalse("an enum value would compare equal", wrongType != BubbleStyle.SYSTEM)
    }
}
