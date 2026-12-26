package org.quesel.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.geom.TurnedBox
import org.quesel.ui.lens.OverlayModes
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration

/** What a finger on the frozen screen does: words ready to tap in Select, circling, and the pull from the top edge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LensTouchTest {
    private lateinit var lens: LensView
    private val events = ArrayList<String>()

    @Before fun open() {
        Prefs.put("capture_filter", "none") // the frame is drawn as it is
        val activity = Robolectric.buildActivity(Activity::class.java)
        activity.get().setTheme(R.style.Theme_Quesel)
        lens = LensView(activity.get())
        lens.frame = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
        activity.setup().get().setContentView(lens, ViewGroup.LayoutParams(1000, 2000))
        shadowOf(Looper.getMainLooper()).idle()
        lens.layout(0, 0, 1000, 2000)
        lens.topStrip.run { bar = 60; pull = 80 }
        lens.readyWords = true
        val tilt = Math.toRadians(30.0).toFloat()
        fun slanted(cx: Float, cy: Float, text: String, line: Int) = TurnedBox(cx, cy, 200f, 40f, tilt).let { t ->
            LensView.Word(t.bounds().let { RectF(it.left, it.top, it.right, it.bottom) }, text, line, t)
        }
        lens.words = listOf(
            LensView.Word(RectF(100f, 300f, 200f, 340f), "one", 0),
            LensView.Word(RectF(210f, 300f, 310f, 340f), "two", 0),
            LensView.Word(RectF(320f, 300f, 420f, 340f), "three", 0),
            slanted(400f, 1000f, "up", 1), slanted(573.2f, 1100f, "hill", 1),
        )
        lens.onSelect = { events += "circle" }
        lens.onTapSelect = { _, x, y -> events += "object ${x.toInt()} ${y.toInt()}" }
        lens.onText = { events += "text $it" }
        lens.onTextCleared = { events += "cleared" }
        lens.onWordsTaken = { events += "words" }
    }

    private var downAt = 0L

    private fun send(action: Int, x: Float, y: Float, age: Long = 0, flags: Int = 0) {
        if (action == MotionEvent.ACTION_DOWN) downAt = SystemClock.uptimeMillis() - age
        val finger = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val at = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = 1f; size = 1f }
        val e = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, 1, arrayOf(finger), arrayOf(at), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, flags)
        lens.onTouchEvent(e)
        e.recycle()
    }

    /** [age]: how long the touch had been on another window before it came here. */
    private fun drag(vararg path: Pair<Float, Float>, hold: Boolean = false, age: Long = 0, service: Boolean = false) {
        val flags = if (service) 0x800 else 0 // FLAG_IS_ACCESSIBILITY_EVENT
        send(MotionEvent.ACTION_DOWN, path[0].first, path[0].second, age, flags)
        if (hold) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        for ((x, y) in path.drop(1)) send(MotionEvent.ACTION_MOVE, x, y, flags = flags)
        send(MotionEvent.ACTION_UP, path.last().first, path.last().second, flags = flags)
    }

    @Test fun aTapTakesTheWordAndATapBesideItTheObject() {
        drag(260f to 320f)
        assertEquals(listOf("words", "text two"), events)
        assertNull("no area is selected", lens.selection)
        events.clear()
        drag(700f to 600f)
        assertEquals(listOf("cleared", "object 700 600"), events)
    }

    @Test fun aSlantedWordIsHitOnItsLineOnly() {
        drag(470f to 1040f) // near the end of "up", 40 px below its middle
        assertEquals(listOf("words", "text up"), events)
        events.clear(); lens.clearTextSelection()
        drag(470f to 960f) // inside its upright bounds, above the text
        assertEquals(listOf("object 470 960"), events)
    }

    @Test fun holdingAWordAndDraggingTakesMore() {
        drag(150f to 320f, 260f to 325f, 370f to 330f, hold = true)
        assertEquals(listOf("words", "text one two three"), events)
        events.clear(); lens.clearTextSelection()
        drag(400f to 1000f, 573f to 1100f, hold = true)
        assertEquals(listOf("words", "text up hill"), events)
    }

    @Test fun aDragFromAWordStillCircles() {
        drag(150f to 320f, 500f to 300f, 600f to 600f, 200f to 640f, 140f to 340f)
        assertEquals(listOf("circle"), events)
    }

    @Test fun severalAreasAndAddingOneKeepTheTap() {
        lens.addMode = true
        drag(260f to 320f)
        lens.addMode = false
        lens.areas = listOf(RectF(0f, 0f, 10f, 10f), RectF(20f, 0f, 30f, 10f))
        drag(260f to 320f)
        assertEquals(listOf("object 260 320", "object 260 320"), events)
    }

    @Test fun theSwipeForTheStatusBarSelectsNothing() {
        drag(540f to 3f, 545f to 200f, 560f to 700f)
        assertEquals(emptyList<String>(), events)
        drag(545f to 160f, 560f to 700f, age = 24) // a quick one, handed over by the status bar's window
        assertEquals(emptyList<String>(), events)
        assertNull(lens.selection)
        drag(545f to 160f, 560f to 700f) // the same stroke begun on the picture
        assertEquals(listOf("circle"), events)
        events.clear()
        drag(540f to 40f, 800f to 200f, 540f to 500f, 300f to 200f, 530f to 50f) // a circle that starts up there
        assertEquals(listOf("circle"), events)
    }

    /** Another app's trigger on the status bar repeats what it took there, by itself or for the finger. */
    @Test fun touchesOnTheStatusBarSelectNothing() {
        drag(270f to 40f)
        drag(270f to 40f, 280f to 66f) // a tap that slid off it
        drag(200f to 40f, 450f to 45f, 700f to 70f) // along the bar
        assertEquals(emptyList<String>(), events)
        assertNull(lens.selection)
        drag(200f to 40f, 450f to 150f, 700f to 300f, service = true) // repeated by an accessibility service
        assertEquals(emptyList<String>(), events)
        drag(200f to 40f, 450f to 150f, 700f to 300f) // the same by hand marks an area
        drag(270f to 700f, service = true) // Switch Access and Voice Access tap like this
        assertEquals(listOf("circle", "object 270 700"), events)
    }

    @Test fun withoutTheSettingOrInTranslateWordsAreNotOffered() {
        lens.modes = OverlayModes(translate = true)
        assertTrue(lens.words.isEmpty())
        lens.modes = OverlayModes()
        assertEquals(5, lens.words.size)
        lens.readyWords = false
        drag(260f to 320f)
        assertEquals(listOf("object 260 320"), events)
    }

    @Test fun nothingIsHighlightedUntilAWordIsTaken() {
        assertEquals("the words are drawn over nothing", 0, colour(330f, 320f))
        drag(260f to 320f)
        assertEquals("the word beside it stays as it is", 0, colour(400f, 320f))
        assertNotNull(colour(260f, 320f).takeIf { it != 0 })
        events.clear(); lens.clearTextSelection()
        drag(400f to 1000f)
        assertNotNull("along the slant", colour(470f, 1040f).takeIf { it != 0 })
        assertEquals("not in the corner of its upright bounds", 0, colour(480f, 960f))
    }

    /** The drawn colour at a frame pixel, without its alpha: the frame itself is black. */
    private fun colour(x: Float, y: Float): Int {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val out = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
        lens.draw(Canvas(out))
        return out.getPixel(x.toInt(), y.toInt()) and 0xFFFFFF
    }
}
