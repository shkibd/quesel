package org.quesel.core.vision

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TapTargetTest {
    private val phoneW = 1080
    private val phoneH = 2400

    @Test
    fun aSmallIconIsAnObject() {
        assertTrue(TapTarget.isPicture(120f, 120f, phoneW, phoneH))
    }

    @Test
    fun aPictureAtTheLimitIsStillAnObject() {
        val side = kotlin.math.sqrt(phoneW.toFloat() * phoneH * TapTarget.MAX_PICTURE_FRACTION)
        assertTrue(TapTarget.isPicture(side - 1f, side - 1f, phoneW, phoneH))
    }

    @Test
    fun aFullWindowPictureIsNotAnObject() {
        // A window-sized node is the usual reason a tap selected the whole screen.
        assertFalse(TapTarget.isPicture(1080f, 2340f, phoneW, phoneH))
        assertFalse(TapTarget.isPicture(phoneW.toFloat(), phoneH.toFloat(), phoneW, phoneH))
    }

    @Test
    fun aWideShortPictureUsesTheFrameArea() {
        // Full width but half the height: 50 % of the frame, still an object-sized picture.
        assertTrue(TapTarget.isPicture(1080f, 1200f, phoneW, phoneH))
        // A third of the height more tips it over the share.
        assertFalse(TapTarget.isPicture(1080f, 1500f, phoneW, phoneH))
    }

    @Test
    fun degeneratePicturesAreNotObjects() {
        assertFalse(TapTarget.isPicture(0f, 100f, phoneW, phoneH))
        assertFalse(TapTarget.isPicture(100f, -1f, phoneW, phoneH))
    }
}
