package org.quesel.core.mt.verify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.mt.MarianConfig

/** Independent check of review finding 10: every config field generation needs is required. */
class MarianConfigVerifyTest {

    private fun json(omit: String? = null, replace: Pair<String, String>? = null): String {
        val fields = linkedMapOf(
            "decoder_start_token_id" to "58100",
            "eos_token_id" to "0",
            "pad_token_id" to "58100",
            "decoder_layers" to "6",
            "decoder_attention_heads" to "8",
            "d_model" to "512",
            "max_length" to "512",
        )
        if (omit != null) fields.remove(omit)
        if (replace != null) fields[replace.first] = replace.second
        return fields.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    @Test
    fun missingRequiredFieldThrowsAndNamesIt() {
        for (key in listOf(
            "decoder_start_token_id", "eos_token_id", "pad_token_id",
            "decoder_attention_heads", "d_model",
        )) {
            val error = assertThrows("missing $key", IllegalArgumentException::class.java) {
                MarianConfig.parse(json(omit = key), null)
            }
            assertTrue("message '${error.message}' should name $key", error.message.orEmpty().contains(key))
        }
    }

    @Test
    fun nonNumericRequiredFieldThrows() {
        assertThrows(IllegalArgumentException::class.java) {
            MarianConfig.parse(json(replace = "d_model" to "\"five hundred\""), null)
        }
    }

    @Test
    fun numericStringIsAccepted() {
        val config = MarianConfig.parse(json(replace = "d_model" to "\"512\""), null)
        assertEquals(512, config.dModel)
    }

    @Test
    fun validConfigParses() {
        val config = MarianConfig.parse(json(), null)
        assertEquals(58100, config.decoderStartId)
        assertEquals(0, config.eosId)
        assertEquals(58100, config.padId)
        assertEquals(6, config.layers)
        assertEquals(8, config.heads)
        assertEquals(512, config.dModel)
        assertEquals(512, config.maxLength)
        // The pad id is always banned even when bad_words_ids is absent from both files.
        assertEquals(listOf(58100), config.badWordIds.toList())
    }

    @Test
    fun layersIsOptional() {
        val config = MarianConfig.parse(json(omit = "decoder_layers"), null)
        assertEquals(null, config.layers)
        assertThrows(IllegalArgumentException::class.java) {
            MarianConfig.parse(json(replace = "decoder_layers" to "\"six\""), null)
        }
    }

    @Test
    fun generationConfigWinsAndNestedBadWordsAreCollected() {
        val config = MarianConfig.parse(
            json(),
            """{"eos_token_id":2,"bad_words_ids":[[7,8],9,"10"]}""",
        )
        assertEquals(2, config.eosId)
        assertEquals(listOf(7, 8, 9, 10, 58100), config.badWordIds.toList())
    }

    @Test
    fun maxLengthDefaultsOnlyWhenAbsent() {
        assertEquals(512, MarianConfig.parse(json(omit = "max_length", replace = null), null).maxLength)
        assertEquals(7, MarianConfig.parse(json(replace = "max_length" to "7"), null).maxLength)
    }
}
