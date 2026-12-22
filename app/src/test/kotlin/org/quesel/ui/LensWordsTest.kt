package org.quesel.ui

import android.graphics.Matrix
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The boxes that make a translation's words selectable. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LensWordsTest {
    private fun words(text: String): List<LensView.Word> {
        val block = LensView.Overlay(RectF(100f, 100f, 400f, 400f), text, 0, 0, lineH = 40f)
        return buildTranslatedWords(listOf(block), Matrix(), Matrix(), 1f, 1000, 1000).single().second
    }

    @Test fun aRunWithoutSpacesIsSelectableOnEveryLine() {
        val words = words("ordinaryletterswithoutanyspacesthatmustbreakoverseverallinesbecausetheyarelong")
        assertTrue("the run wraps", words.size > 2)
        for (w in words) assertTrue("'${w.text}' is ${w.rect}", w.rect.width() > 8f * w.text.length)
        assertEquals("each piece is on its own line", words.size, words.map { it.line }.distinct().size)
    }

    @Test fun wordsOnALineDoNotOverlap() {
        val words = words("one two three four five six seven eight nine ten eleven twelve")
        for ((a, b) in words.zipWithNext()) if (a.line == b.line) assertTrue("${a.text} ${b.text}", a.rect.right <= b.rect.left)
        for (w in words) assertTrue("'${w.text}' is ${w.rect}", w.rect.width() > 0f)
    }

    @Test fun aRightToLeftWordHasABox() {
        for (w in words("שלום עולם")) assertTrue("'${w.text}' is ${w.rect}", w.rect.width() > 0f)
    }
}
