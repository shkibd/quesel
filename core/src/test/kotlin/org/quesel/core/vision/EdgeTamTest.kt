package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.ocr.ArgbImage

class EdgeTamTest {
    @Test
    fun flatColourNormalisesPerChannel() {
        val argb = (0xFF shl 24) or (200 shl 16) or (100 shl 8) or 50
        val t = EdgeTam.tensor(ArgbImage(1080, 2340, IntArray(1080 * 2340) { argb }))
        val plane = EdgeTam.WIDTH * EdgeTam.HEIGHT
        assertEquals(3 * plane, t.size)
        assertEquals((200 / 255f - 0.485f) / 0.229f, t[0], 1e-4f)
        assertEquals((100 / 255f - 0.456f) / 0.224f, t[plane + 1234], 1e-4f)
        assertEquals((50 / 255f - 0.406f) / 0.225f, t[2 * plane + plane - 1], 1e-4f)
    }

    @Test
    fun leftHalfRedRightHalfBlueKeepsTheSplit() {
        val red = (0xFF shl 24) or (255 shl 16)
        val blue = (0xFF shl 24) or 255
        val t = EdgeTam.tensor(ArgbImage(896, 2048, IntArray(896 * 2048) { if (it % 896 < 448) red else blue }))
        assertEquals((1f - 0.485f) / 0.229f, t[10 * EdgeTam.WIDTH + 100], 1e-4f)
        assertEquals((0f - 0.485f) / 0.229f, t[10 * EdgeTam.WIDTH + 300], 1e-4f)
    }

    @Test
    fun pointPromptScalesToTheNetworkAndPads() {
        val (c, l) = EdgeTam.pointPrompt(540f, 1170f, 1080, 2340)
        assertEquals(224f, c[0], 1e-3f)
        assertEquals(512f, c[1], 1e-3f)
        assertEquals(listOf(1f, -1f, -1f, -1f, -1f), l.toList())
    }

    @Test
    fun aTapLooksAtAllOfAnUprightScreen() {
        for ((w, h) in listOf(1080 to 2400, 1440 to 3200, 1080 to 1920, 1200 to 1600)) {
            val r = EdgeTam.window(w, h, 5f, 5f)
            assertEquals("$w x $h", listOf(0, 0, w, h), listOf(r.left, r.top, r.width, r.height))
        }
    }

    @Test
    fun aTapInALongScreenshotLooksAroundTheFinger() {
        val r = EdgeTam.window(1000, 10000, 500f, 6000f)
        assertEquals(listOf(0, 1000, 2600), listOf(r.left, r.width, r.height))
        assertEquals(6000f, r.top + r.height / 2f, 1f)
        assertEquals("at the end it stays inside", 10000 - 2600, EdgeTam.window(1000, 10000, 500f, 9990f).top)
    }

    @Test
    fun aTapInALandscapeScreenLooksAtAnUprightPart() {
        val r = EdgeTam.window(2400, 1080, 2300f, 500f)
        assertEquals(1080, r.height)
        assertEquals(830, r.width)
        assertEquals(2400 - 830, r.left)
    }
}
