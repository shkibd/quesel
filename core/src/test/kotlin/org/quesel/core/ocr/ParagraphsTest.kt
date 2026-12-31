package org.quesel.core.ocr

import org.junit.Assert.assertEquals
import org.junit.Test

class ParagraphsTest {
    private fun line(text: String) =
        TextLine(text, Quad(floatArrayOf(0f, 10f, 10f, 0f), floatArrayOf(0f, 0f, 10f, 10f)), 0.99f, FloatArray(0))

    @Test
    fun aHyphenJoinsALowerCaseContinuation() {
        assertEquals("cooperate", Paragraphs.paragraph(listOf(line("co-"), line("operate"))))
    }

    @Test
    fun aHyphenBeforeACapitalStaysAndTheLinesAreSeparated() {
        assertEquals("co- Operate", Paragraphs.paragraph(listOf(line("co-"), line("Operate"))))
    }

    @Test
    fun whitespaceAndLineEndingsAreTrimmed() {
        assertEquals("first line second", Paragraphs.paragraph(listOf(line("  first line\r\n"), line("\tsecond  "))))
    }

    @Test
    fun blankLinesSeparateNothing() {
        assertEquals("one two", Paragraphs.paragraph(listOf(line("one"), line(""), line("   "), line("two"))))
    }

    /** A line [top] px down, from x = 0 to [right], 20 px tall. */
    private fun at(text: String, top: Float, right: Float) =
        TextLine(text, Quad(floatArrayOf(0f, right, right, 0f), floatArrayOf(top, top, top + 20f, top + 20f)), 0.99f, FloatArray(0))

    @Test
    fun aListOfShortItemsKeepsOneItemPerLine() {
        val items = listOf("Silesian" to 80f, "Małopolska" to 100f, "Lublin" to 60f, "Opole region" to 200f)
        val lines = items.mapIndexed { i, (t, r) -> at(t, 30f * i, r) }
        assertEquals("Silesian\nMałopolska\nLublin\nOpole region", Paragraphs.paragraph(lines))
    }

    @Test
    fun aWrappedParagraphJoinsWithSpaces() {
        val lines = listOf(
            at("The weather at the weekend will be", 0f, 340f),
            at("Sunny with a light breeze from the", 30f, 336f),
            at("west.", 60f, 50f),
        )
        assertEquals("The weather at the weekend will be Sunny with a light breeze from the west.", Paragraphs.paragraph(lines))
    }

    @Test
    fun aSentenceThatEndsShortOfTheEdgeKeepsItsBreak() {
        val lines = listOf(
            at("The shop opens at nine every day of the", 0f, 390f),
            at("week.", 30f, 50f),
            at("Closed on public holidays and in the", 60f, 360f),
        )
        assertEquals("The shop opens at nine every day of the week.\nClosed on public holidays and in the", Paragraphs.paragraph(lines))
    }

    @Test
    fun aCapitalisedWordTooLongForTheGapWasWrapped() {
        val lines = listOf(
            at("Last year the trains to the city of", 0f, 350f),
            at("Constantinople ran late every day", 30f, 330f),
        )
        assertEquals("Last year the trains to the city of Constantinople ran late every day", Paragraphs.paragraph(lines))
    }

    /** A line [top] px down from x = [left] to [right], 40 px tall. */
    private fun span(text: String, top: Float, left: Float, right: Float) =
        TextLine(text, Quad(floatArrayOf(left, right, right, left), floatArrayOf(top, top, top + 40f, top + 40f)), 0.99f, FloatArray(0))

    @Test
    fun aCentredCaptionIsOneSentenceNotAList() {
        // A meme's caption: short centred lines, each starting with a capital.
        val lines = listOf(span("KOCHAM PICIE", 0f, 100f, 500f), span("WRZATKU", 50f, 180f, 420f))
        assertEquals("KOCHAM PICIE WRZATKU", Paragraphs.paragraph(lines))
        val four = listOf(
            span("miejsce 1 w", 0f, 140f, 460f), span("powiatowym", 50f, 150f, 450f),
            span("konkursie unikania", 100f, 40f, 560f), span("salmonelli", 150f, 160f, 440f),
        )
        assertEquals("miejsce 1 w powiatowym konkursie unikania salmonelli", Paragraphs.paragraph(four))
    }

    @Test
    fun aCentredSentenceThatEndedEarlyKeepsItsBreak() {
        val lines = listOf(span("Koniec.", 0f, 250f, 350f), span("Nowe zdanie tutaj zaczyna", 50f, 0f, 600f))
        assertEquals("Koniec.\nNowe zdanie tutaj zaczyna", Paragraphs.paragraph(lines))
    }

    @Test
    fun aSentenceWrappedInANarrowBoxIsNotAList() {
        // A badge on a meme: left-aligned, short lines, but one has three words.
        val lines = listOf(
            span("miejsce 1 w", 0f, 0f, 220f), span("powiatowym", 50f, 0f, 200f),
            span("konkursie unikania", 100f, 0f, 330f), span("salmonelli", 150f, 0f, 180f),
        )
        assertEquals("miejsce 1 w powiatowym konkursie unikania salmonelli", Paragraphs.paragraph(lines))
    }

    @Test
    fun aCapitalInCapitalsStartsNoSentence() {
        val lines = listOf(span("UPRAWNIENIA", 0f, 100f, 400f), span("NA WÓZEK WIDŁOWY", 50f, 0f, 500f))
        assertEquals("UPRAWNIENIA NA WÓZEK WIDŁOWY", Paragraphs.paragraph(lines))
    }

    @Test
    fun aWrappedJapaneseSentenceIsJoinedWithoutSpaces() {
        val two = listOf(at("画面の上部からクイック設定に「色補正」を追加する", 0f, 480f), at("こともできます", 30f, 140f))
        assertEquals("画面の上部からクイック設定に「色補正」を追加することもできます", Paragraphs.paragraph(two))
        val foreign = listOf(at("このアプリは", 0f, 126f), at("Android", 30f, 70f), at("で使えます。", 60f, 120f))
        assertEquals("このアプリはAndroidで使えます。", Paragraphs.paragraph(foreign))
    }

    @Test
    fun aListInJapaneseKeepsOneItemPerLine() {
        val menu = listOf(at("ネットワークとインターネット", 0f, 280f), at("音", 30f, 20f), at("ディスプレイ", 60f, 120f), at("壁紙", 90f, 40f))
        assertEquals("ネットワークとインターネット\n音\nディスプレイ\n壁紙", Paragraphs.paragraph(menu))
        assertEquals("画面\n音", Paragraphs.paragraph(listOf(at("画面", 0f, 40f), at("音", 30f, 20f))))
    }

    @Test
    fun aJapaneseSentenceThatEndedEarlyKeepsItsBreak() {
        val lines = listOf(at("保存しました。", 0f, 140f), at("この操作を取り消すことはできません。", 30f, 360f))
        assertEquals("保存しました。\nこの操作を取り消すことはできません。", Paragraphs.paragraph(lines))
    }

    @Test
    fun koreanKeepsItsSpacesAndThaiHasNone() {
        assertEquals("화면 설정을 변경합니다", Paragraphs.paragraph(listOf(at("화면 설정을", 0f, 110f), at("변경합니다", 30f, 100f))))
        assertEquals("การตั้งค่าหน้าจอ", Paragraphs.paragraph(listOf(at("การตั้งค่า", 0f, 100f), at("หน้าจอ", 30f, 100f))))
        assertEquals("เปิด Android", Paragraphs.paragraph(listOf(at("เปิด", 0f, 80f), at("Android", 30f, 70f))))
    }
}
