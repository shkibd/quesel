package org.quesel.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

/** On an English page, the missing model is that of its foreign text, not "English → English". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TranslationMissingModelTest {
    private val page = listOf(
        "The library is open every day of the week, and on Saturdays until late in the evening.",
        "Members can borrow up to ten books at a time and keep them for four weeks.",
    )

    // Off the main thread: on it the language is never identified.
    private fun failure(texts: List<String>) =
        App.io.submit(Callable { runSafely { Translation.translate(texts, "en", "local") }.exceptionOrNull() }).get(20, TimeUnit.SECONDS)

    @Test fun namesTheForeignTextsLanguage() {
        val missing = failure(page + "図書館は毎日開いています。土曜日は夜遅くまで利用できます。" +
            "一度に十冊まで借りることができ、四週間手元に置いておくことができます。新しい利用者は受付で名前と住所を伝えてください。")
        assertTrue("$missing", missing is NeedsModelException)
        assertEquals("No offline model for Japanese → English", missing?.message)
    }

    /** One label is no reason to ask for a model. */
    @Test fun aForeignLabelAsksForNothing() = assertNull(failure(page + "おしらせ"))

    /** A line taken for Luxembourgish on a German page needs the page's model, not one that does not exist. */
    @Test fun aLineReadWronglyGoesWithItsPage() {
        val german = listOf("Seit Wochen kämpft eine Frau darum, mit ihrem Kind zu ihrem Mann nach Deutschland zu kommen.",
            "Die Regierung in Berlin will die Regeln im kommenden Jahr ändern, sagte die Ministerin am Samstag.")
        val missing = App.io.submit(Callable { runSafely { Translation.translate(listOf("Sendung verpasst?"), "en", "local", context = german) }.exceptionOrNull() })
            .get(20, TimeUnit.SECONDS)
        assertEquals("No offline model for German → English", missing?.message)
    }

    @Test fun anAddressNeedsNoModel() {
        val address = listOf("https://www.zdfheute.de/")
        val out = App.io.submit(Callable { Translation.translate(address, "en", "local") }).get(20, TimeUnit.SECONDS)
        assertEquals(address, out.texts)
    }
}
