package org.quesel.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.App
import org.quesel.ml.NeedsModelException
import org.quesel.runSafely
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/** On an English page, the missing model is that of its foreign label, not "English → English". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranslationMissingModelTest {
    private val page = listOf(
        "The library is open every day of the week, and on Saturdays until late in the evening.",
        "Members can borrow up to ten books at a time and keep them for four weeks.",
        "おしらせ",
    )

    @Test fun namesTheForeignLabelsLanguage() {
        // Off the main thread: on it the language is never identified.
        val missing = App.io.submit(Callable { runSafely { Translation.translate(page, "en", "local") }.exceptionOrNull() })
            .get(20, TimeUnit.SECONDS)
        assertTrue("$missing", missing is NeedsModelException)
        assertEquals("No offline model for Japanese → English", missing?.message)
    }
}
