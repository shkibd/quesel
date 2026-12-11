package org.quesel.core.langid

import java.io.File
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.json.MiniJson

/**
 * Runs the Kotlin port on the gcld3 3.0.13 fixture and compares both APIs:
 * identify() with FindTopNMostFreqLangs and rank() with FindLanguage.
 */
class Cld3ReferenceTest {
    @Test
    fun matchesTheOfficialBinding() {
        val modelPath = requireNotNull(System.getProperty("quesel.langidAsset")) { "quesel.langidAsset" }
        val fixture = requireNotNull(javaClass.getResource("/langid/cld3-reference.jsonl"))
        val model = File(modelPath).inputStream().use { Cld3Model.read(it) }
        val cld3 = Cld3(model)

        var texts = 0
        var topMismatches = 0
        var singleMismatches = 0
        var probabilityMismatches = 0
        var reliabilityMismatches = 0
        var maxDifference = 0.0
        var requiredTexts = 0
        var requiredMismatches = 0
        val details = ArrayList<String>()

        fixture.openStream().bufferedReader(Charsets.UTF_8).forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            @Suppress("UNCHECKED_CAST")
            val row = MiniJson.parse(line) as Map<String, Any?>
            val text = row["text"] as String
            val code = row["language"] as String?
            val single = row["single"] as Map<*, *>
            val top = row["top"] as List<*>
            val expectedTop = top.map { it as Map<*, *> }

            texts++
            val gotTop = cld3.identify(text, 3)
            if (gotTop.size != 3) {
                details.add("$text: identify returned ${gotTop.size} entries")
                topMismatches++
            } else {
                for (index in 0 until 3) {
                    val expected = expectedTop[index]
                    val actual = gotTop[index]
                    val expectedLanguage = expected["language"] as String
                    if (actual.language != expectedLanguage) {
                        if (index == 0) topMismatches++
                        details.add("$text: top[$index] ${actual.language} != $expectedLanguage")
                    }
                    val expectedProbability = number(expected["probability"])
                    val difference = abs(actual.probability.toDouble() - expectedProbability)
                    maxDifference = maxOf(maxDifference, difference)
                    if (difference > 1e-4) {
                        if (index == 0) probabilityMismatches++
                        details.add("$text: top[$index] probability ${actual.probability} != $expectedProbability (d=$difference)")
                    }
                    if (actual.reliable != (expected["reliable"] as Boolean)) {
                        reliabilityMismatches++
                        details.add("$text: top[$index] reliable ${actual.reliable} != ${expected["reliable"]}")
                    }
                }
            }

            val gotSingle = cld3.rank(text, 1).first()
            val expectedSingle = single["language"] as String
            if (gotSingle.language != expectedSingle) {
                singleMismatches++
                details.add("$text: rank ${gotSingle.language} != $expectedSingle")
            }
            val expectedSingleProbability = number(single["probability"])
            val singleDifference = abs(gotSingle.probability.toDouble() - expectedSingleProbability)
            maxDifference = maxOf(maxDifference, singleDifference)
            if (singleDifference > 1e-4) {
                details.add("$text: rank probability ${gotSingle.probability} != $expectedSingleProbability (d=$singleDifference)")
            }
            if (gotSingle.reliable != (single["reliable"] as Boolean)) {
                reliabilityMismatches++
                details.add("$text: rank reliable ${gotSingle.reliable} != ${single["reliable"]}")
            }

            if (code != null && text.codePointCount(0, text.length) >= 20) {
                requiredTexts++
                if (gotTop.first().language != expectedTop.first()["language"]) requiredMismatches++
            }
        }

        println("CLD3 reference: $texts texts, top mismatches $topMismatches, rank mismatches $singleMismatches, " +
            "probability mismatches $probabilityMismatches, reliability mismatches $reliabilityMismatches, " +
            "max difference $maxDifference")
        details.take(80).forEach { println("CLD3 DIFF: $it") }
        if (details.size > 80) println("CLD3 DIFF: ... ${details.size - 80} more")
        val agreement = 1.0 - topMismatches.toDouble() / texts
        println("CLD3 top-language agreement: $agreement; long MtLanguages texts: $requiredTexts, mismatches $requiredMismatches")
        assertTrue("top-language agreement below 98%", agreement >= 0.98)
        assertTrue("long MtLanguages texts disagree", requiredMismatches == 0)
        assertTrue("probability differs by more than 1e-4", probabilityMismatches == 0 && maxDifference <= 1e-4)
        assertTrue("reliability differs", reliabilityMismatches == 0)
    }

    private fun number(value: Any?): Double = when (value) {
        is Double -> value
        is Long -> value.toDouble()
        is Int -> value.toDouble()
        else -> error("not a number: $value")
    }
}
