package org.quesel.ui

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.R
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The switches at the top of the overlay, as they are in its layout. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SlidingSwitchTest {
    private lateinit var overlay: View

    @Before
    fun setUp() {
        overlay = LayoutInflater.from(ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_Quesel)).inflate(R.layout.lens, null)
    }

    private fun named(id: Int, room: Int): List<Boolean> {
        val group = overlay.findViewById<SlidingSwitch>(id)
        group.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        group.layout(0, 0, group.measuredWidth, group.measuredHeight)
        return (0 until group.childCount).map { !(group.getChildAt(it) as MaterialButton).text.isNullOrEmpty() }
    }

    @Test
    fun withoutRoomOnlyThePickedSourceIsNamed() {
        val source = overlay.findViewById<SlidingSwitch>(R.id.source)
        source.check(R.id.source_device)
        assertEquals(listOf(true, true), named(R.id.source, 2000))
        val tooLittle = source.measuredWidth - 1
        assertEquals(listOf(true, false), named(R.id.source, tooLittle))
        val width = source.measuredWidth
        source.check(R.id.source_online)
        assertEquals(listOf(false, true), named(R.id.source, tooLittle))
        assertEquals("the switch keeps its width", width, source.measuredWidth)
        assertEquals(listOf(true, true), named(R.id.source, 2000))
    }

    @Test
    fun modesAreIconsAloneWithoutRoomAndStillSayWhatTheyAre() {
        assertEquals(listOf(true, true), named(R.id.modes, 2000))
        assertEquals(listOf(false, false), named(R.id.modes, overlay.findViewById<View>(R.id.modes).measuredWidth - 1))
        assertTrue(listOf(R.id.mode_text, R.id.mode_translate).none { overlay.findViewById<View>(it).contentDescription.isNullOrEmpty() })
    }
}
