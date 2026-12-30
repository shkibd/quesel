package org.quesel.ui

import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.R
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSearchTest {
    @Before fun setUp() { Prefs.sp.edit().clear().commit() }

    private val activity by lazy { Robolectric.buildActivity(SettingsActivity::class.java).setup().get() }

    private fun <T : PreferenceFragmentCompat> show(fragment: T): T {
        activity.supportFragmentManager.beginTransaction().replace(R.id.container, fragment).commitNow()
        return fragment
    }

    private fun rows(group: PreferenceGroup): List<Preference> =
        (0 until group.preferenceCount).map(group::getPreference).flatMap { if (it is PreferenceGroup) rows(it) else listOf(it) }

    private fun found(query: String): List<String> {
        val page = show(SearchFragment())
        page.update(query)
        return rows(page.preferenceScreen).map { it.title.toString() }
    }

    @Test
    fun whatPeopleTypeIsFound() {
        assertEquals("Quick setup", found("quick setup").first())
        assertEquals("Text recognition", found("text recognition").first())
        assertTrue("Text recognition" in found("OCR"))
        assertTrue("Text recognition" in found("thai"))
        assertEquals("Google Lens", found("google lens").first())
        assertEquals("Duck.ai", found("duck.ai").first())
        assertEquals("Finnish", found("suomi").first())
        assertTrue("no match says so", found("zzzz").single().contains("zzzz"))
    }

    @Test
    fun theLanguagePageSearchesItsOwnList() {
        val page = show(ModelsTranslationFragment())
        val all = rows(page.preferenceScreen).size
        page.filter("suomi")
        val shown = rows(page.preferenceScreen).mapNotNull { it.key }.filter { it.startsWith("pack_") }
        assertTrue("$shown", shown.isNotEmpty() && shown.all { "fi" in it })
        page.filter("")
        assertEquals(all, rows(page.preferenceScreen).size)
    }
}
