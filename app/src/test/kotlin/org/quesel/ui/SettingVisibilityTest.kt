package org.quesel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.quesel.Prefs
import org.quesel.core.settings.CaptureFilter
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

/** Which settings the pages show and the settings search offers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingVisibilityTest {
    @Before fun setUp() { Prefs.sp.edit().clear().commit() }

    @Test fun rowsOfAFeatureThatIsOffAreHidden() {
        Prefs.put("smart_select", false)
        assertFalse(SettingVisibility.shows("mark_objects"))
        assertFalse(SettingVisibility.shows("object_alone"))
        assertTrue(SettingVisibility.shows("text_ready"))
        Prefs.put("pre_read", false)
        assertFalse(SettingVisibility.shows("text_ready"))
        assertFalse("nor do its words get offered", Prefs.textReady)
        Prefs.put("smart_select", true)
        assertTrue(SettingVisibility.shows("mark_objects"))
        assertTrue(SettingVisibility.shows("object_alone"))
    }

    @Test fun aFilterShowsOnlyItsOwnColour() {
        for (filter in CaptureFilter.entries) {
            Prefs.put("capture_filter", filter.wire)
            val shown = Theming.FILTER_COLORS.values.map { it.first }.filter { SettingVisibility.shows(it) }
            assertEquals(listOfNotNull(Theming.FILTER_COLORS[filter]?.first), shown)
        }
    }

    @Test fun aRowWithoutARuleAlwaysShows() {
        assertTrue(SettingVisibility.shows(null))
        assertTrue(SettingVisibility.shows("text_engine"))
    }

    /** A renamed row would silently lose its rule. */
    @Test fun everyRuleNamesARowOnAPage() {
        val rows = HashSet<String>()
        for (page in SettingsPage.entries) {
            val p = App.instance.resources.getXml(page.xml)
            while (p.next() != XmlPullParser.END_DOCUMENT)
                if (p.eventType == XmlPullParser.START_TAG) p.getAttributeValue("http://schemas.android.com/apk/res-auto", "key")?.let(rows::add)
        }
        assertEquals(emptySet<String>(), SettingVisibility.keys - rows)
    }
}
