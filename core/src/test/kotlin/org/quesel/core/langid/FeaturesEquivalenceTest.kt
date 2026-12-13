package org.quesel.core.langid

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.json.MiniJson

/**
 * Review 4.8.1 and 4.8.2: building the transformed character buffer once and selecting the top N
 * with primitive arithmetic must leave the feature scores, the language order and the
 * probabilities bit for bit as they were. [OldK1Features] and [OldK1Cld3] are the old copies.
 */
class FeaturesEquivalenceTest {
    private fun model(): Cld3Model {
        val path = System.getProperty("quesel.langidAsset")
        assumeTrue("quesel.langidAsset is not set", path != null)
        val file = File(requireNotNull(path))
        assumeTrue("CLD3 asset missing: $file", file.isFile)
        return file.inputStream().use { Cld3Model.read(it) }
    }

    @Test
    fun `fixture texts give bit-identical features`() {
        val model = model()
        val texts = fixtureTexts()
        assertTrue("the CLD3 reference fixture is empty", texts.isNotEmpty())
        for (text in texts) {
            assertSameScores(text, text.toByteArray(Charsets.UTF_8), model)
        }
        println("K1 CLD3: ${texts.size} fixture texts give bit-identical feature scores")
    }

    @Test
    fun `random script texts give bit-identical features`() {
        val model = model()
        val random = Random(20261211)
        val texts = randomTexts(random, 150)
        for (text in texts) {
            assertSameScores(text, text.toByteArray(Charsets.UTF_8), model)
        }
        println("K1 CLD3: ${texts.size} random texts give bit-identical feature scores")
    }

    @Test
    fun `rank and identify stay bit-identical`() {
        val model = model()
        val now = Cld3(model)
        val old = OldK1Cld3(model)
        val random = Random(777)
        // Every tenth fixture row keeps the test quick; the feature tests above use them all.
        val texts = fixtureTexts().filterIndexed { index, _ -> index % 10 == 0 } + randomTexts(random, 80)
        assertTrue("no texts to compare", texts.isNotEmpty())
        for (text in texts) {
            for (topN in intArrayOf(1, 2, 3, 5, 32, model.languages.size)) {
                assertSameGuesses(text, topN, old.rank(text, topN), now.rank(text, topN))
            }
            assertSameGuesses(text, 1, old.identify(text, 1), now.identify(text, 1))
            assertSameGuesses(text, 3, old.identify(text, 3), now.identify(text, 3))
            assertSameGuesses(text, 5, old.identify(text, 5), now.identify(text, 5))
        }
        println("K1 CLD3: ${texts.size} texts give bit-identical rank and identify results")
    }

    private fun assertSameScores(text: String, bytes: ByteArray, model: Cld3Model) {
        val before = OldK1Features.scores(model, bytes)
        val after = Features.scores(model, bytes)
        assertEquals("score count for '${text.take(40)}'", before.size, after.size)
        for (index in before.indices) {
            assertEquals(
                "score $index for '${text.take(40)}'",
                java.lang.Float.floatToRawIntBits(before[index]),
                java.lang.Float.floatToRawIntBits(after[index]),
            )
        }
    }

    private fun assertSameGuesses(text: String, topN: Int, before: List<OldGuess>, after: List<Guess>) {
        assertEquals("$topN guesses for '${text.take(40)}'", before.size, after.size)
        for (index in before.indices) {
            assertEquals("$topN language[$index] for '${text.take(40)}'", before[index].language, after[index].language)
            assertEquals(
                "$topN probability[$index] for '${text.take(40)}'",
                java.lang.Float.floatToRawIntBits(before[index].probability),
                java.lang.Float.floatToRawIntBits(after[index].probability),
            )
            assertEquals("$topN reliable[$index] for '${text.take(40)}'", before[index].reliable, after[index].reliable)
        }
    }

    private fun fixtureTexts(): List<String> {
        val stream = javaClass.getResourceAsStream("/langid/cld3-reference.jsonl") ?: return emptyList()
        return stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.filter { it.isNotBlank() }.map { line ->
                @Suppress("UNCHECKED_CAST")
                val row = MiniJson.parse(line) as Map<String, Any?>
                row["text"] as String
            }.toList()
        }
    }

    /** Texts in the scripts CLD3 is tuned for, including empty and long ones. */
    private fun randomTexts(random: Random, count: Int): List<String> {
        val alphabets = listOf(
            "abcdefghijklmnopqrstuvwxyz",
            "абвгдеёжзийклмнопрстуфхцчшщыьэюя",
            "αβγδεζηθικλμνξοπρστυφχψω",
            "אבגדהוזחטיכלמנסעפצקרשת",
            "ابتثجحخدذرزسشصضطظعغفقكلمنهوي",
            "अआइईउऊएऐओऔकखगघचछजझटठडढतथदधनपफबभमयरलवशषसह",
            "的一是不了人我在有他这中大来上国个到说们为子和你地出道也时年得就那要下以生会自着去之",
            "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん",
            "가나다라마바사아자차카타파하거너더러머버서어저처커터퍼허",
            "กขฃคฅฆงจฉชซฌญฎฏฐฑฒณดตถทธนบปผฝพฟภมยรลวศษสหฬอฮ",
        )
        val sizes = intArrayOf(0, 1, 2, 5, 20, 100, 300, 700, 1200, 3000)
        return List(count) { index ->
            val alphabet = alphabets[random.nextInt(alphabets.size)]
            val size = if (index < sizes.size) sizes[index] else random.nextInt(1500)
            val builder = StringBuilder(size)
            for (position in 0 until size) {
                when (random.nextInt(20)) {
                    0 -> builder.append(' ')
                    1 -> builder.append(('0' + random.nextInt(10)))
                    2 -> builder.append("，。、!?.,;:".random(random))
                    else -> builder.append(alphabet[random.nextInt(alphabet.length)])
                }
            }
            builder.toString()
        }
    }
}
