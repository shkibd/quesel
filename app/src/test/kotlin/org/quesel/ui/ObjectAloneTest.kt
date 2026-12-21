package org.quesel.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.vision.ObjectOutline
import org.quesel.ui.lens.SelectionAction
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Searching a tapped object with and without its background: what each area sends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ObjectAloneTest {
    /** A dark blue (0, 0, 128) screen; the object is a square in the middle of the selected rectangle. */
    private val frame = ArgbImage(200, 200, IntArray(200 * 200) { -16777088 })
    private val rect = Rect(40, 40, 160, 160)
    private val loop = floatArrayOf(70f, 70f, 130f, 70f, 130f, 130f, 70f, 130f)

    @Before fun setUp() { Prefs.sp.edit().clear().commit() }

    private fun decode(jpeg: ByteArray): Bitmap = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
    private fun isWhite(c: Int) = Color.red(c) > 240 && Color.green(c) > 240 && Color.blue(c) > 240
    private fun isBlue(c: Int) = Color.red(c) < 40 && Color.blue(c) in 90..170

    @Test fun withoutBackgroundOnlyTheObjectIsUploaded() {
        val sent = decode(MultiSearch.jpeg(frame, listOf(rect), listOf(loop)))
        assertEquals(120, sent.width); assertEquals(120, sent.height)
        assertTrue("the background is white", isWhite(sent.getPixel(5, 5)))
        assertTrue("the object stays", isBlue(sent.getPixel(60, 60)))
    }

    @Test fun eachOfSeveralAreasKeepsItsOwnChoice() {
        val sent = decode(MultiSearch.jpeg(frame, listOf(rect, rect), listOf(loop, null)))
        assertTrue("first without", isWhite(sent.getPixel(5, 5)))
        assertTrue("second with", isBlue(sent.getPixel(sent.width - 6, 5)))
    }

    @Test fun theChoiceBelongsToTheAreaAndNeedsAnObject() {
        val areas = SelectionAreas()
        val a = areas.add(RectF(rect), SelectionAction.NONE)
        assertNull("the setting is off", areas.aloneIn(rect))
        a.alone = true
        assertNull("a drawn area has no object to cut out", areas.aloneIn(rect))
        a.found = ObjectOutline(loop, 1f)
        assertSame(loop, areas.aloneIn(rect))
        assertNull("another rectangle", areas.aloneIn(Rect(0, 0, 9, 9)))
    }

    @Test fun theSettingIsTheStartingChoice() {
        Prefs.put("object_alone", true)
        assertTrue(SelectionAreas().add(RectF(rect), SelectionAction.NONE).alone)
    }
}
