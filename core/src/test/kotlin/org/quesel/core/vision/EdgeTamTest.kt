package org.quesel.core.vision

import org.junit.Assert.assertEquals
import org.junit.Test
import org.quesel.core.geom.Box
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
    fun boxPromptScalesCornersAndPads() {
        val (c, l) = EdgeTam.boxPrompt(Box(108f, 234f, 540f, 1170f), 1080, 2340)
        assertEquals(44.8f, c[0], 1e-3f); assertEquals(102.4f, c[1], 1e-3f)
        assertEquals(224f, c[2], 1e-3f); assertEquals(512f, c[3], 1e-3f)
        assertEquals(listOf(2f, 3f, -1f, -1f, -1f), l.toList())
    }

    @Test
    fun gridWindowGrowsTheBox() {
        val w = EdgeTam.gridWindow(Box(100f, 100f, 200f, 300f), 1000, 1000, grow = 0.1f)
        assertEquals(90f * 0.112f, w.left, 1e-3f); assertEquals(80f * 0.256f, w.top, 1e-3f)
        assertEquals(210f * 0.112f, w.right, 1e-3f); assertEquals(320f * 0.256f, w.bottom, 1e-3f)
    }
}
