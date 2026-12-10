package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class SecurePaneTest {
    private val black = 0xFF000000.toInt() // ARGB pixels in a test image, not a UI colour
    private val white = 0xFFFFFFFF.toInt()

    /** A [w]x[h] screen where [paint] gives each pixel. */
    private fun screen(w: Int, h: Int, paint: (Int, Int) -> Int) =
        ArgbImage(w, h, IntArray(w * h) { paint(it % w, it / w) })

    private fun b(l: Int, t: Int, r: Int, bt: Int) = SecurePane.Bounds(l, t, r, bt)

    @Test fun splitScreenSecureHalfIsReported() {
        // Top half a normal app with text, bottom half blacked out by the platform.
        val img = screen(100, 200) { x, y -> if (y < 100) (if (x % 7 == 0) black else white) else black }
        val wins = listOf(b(0, 0, 100, 100), b(0, 100, 100, 200))
        assertEquals(setOf(1), SecurePane.blackedOut(img, 1f, wins))
    }

    @Test fun darkAppWithVisibleTextIsNotReported() {
        // A black-themed app: mostly black, but its text shows.
        val img = screen(100, 100) { x, y -> if (y in 40..44 && x in 10..90) 0xFFC0C0C0.toInt() else black }
        assertEquals(emptySet<Int>(), SecurePane.blackedOut(img, 1f, listOf(b(0, 0, 100, 100))))
    }

    @Test fun onlyTheUncoveredPartCounts() {
        // A secure window under a floating white window: the visible rest is black.
        val img = screen(100, 100) { x, y -> if (x in 60..89 && y in 10..39) white else black }
        val wins = listOf(b(60, 10, 90, 40), b(0, 0, 100, 100))
        assertEquals(setOf(1), SecurePane.blackedOut(img, 1f, wins))
    }

    @Test fun blendedEdgesAreSkipped() {
        // A scaled copy blends the black pane's first rows with the white window above it.
        val img = screen(50, 100) { _, y -> when { y < 50 -> white; y == 50 -> 0xFF808080.toInt(); else -> black } }
        val wins = listOf(b(0, 0, 100, 100), b(0, 100, 100, 200))
        assertEquals(setOf(1), SecurePane.blackedOut(img, 0.5f, wins))
    }

    @Test fun aHiddenOrTinyWindowIsNotReported() {
        val img = screen(100, 100) { _, _ -> black }
        // The second window lies entirely under the first; the third is a single pixel.
        val wins = listOf(b(0, 0, 100, 100), b(10, 10, 50, 50), b(5, 5, 6, 6))
        assertEquals(setOf(0), SecurePane.blackedOut(img, 1f, wins))
    }

    @Test fun windowsOutsideTheImageAreClamped() {
        val img = screen(100, 100) { _, _ -> black }
        assertEquals(setOf(0), SecurePane.blackedOut(img, 1f, listOf(b(-50, -50, 150, 150))))
        assertEquals(emptySet<Int>(), SecurePane.blackedOut(img, 1f, listOf(b(200, 200, 300, 300))))
    }
}
