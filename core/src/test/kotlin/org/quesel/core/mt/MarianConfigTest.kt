package org.quesel.core.mt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarianConfigTest {

    private fun json(vararg omit: String): String {
        val fields = linkedMapOf(
            "decoder_start_token_id" to 58100,
            "eos_token_id" to 0,
            "pad_token_id" to 58100,
            "decoder_layers" to 6,
            "decoder_attention_heads" to 8,
            "d_model" to 512,
            "max_length" to 512,
        )
        for (key in omit) fields.remove(key)
        return fields.entries.joinToString(",", "{", "}") { "\"${it.key}\":${it.value}" }
    }

    @Test
    fun requiresEveryFieldGenerationUses() {
        for (key in listOf(
            "decoder_start_token_id",
            "eos_token_id",
            "pad_token_id",
            "decoder_attention_heads",
            "d_model",
        )) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                MarianConfig.parse(json(key), null)
            }
            assertTrue("message for $key was ${error.message}", error.message.orEmpty().contains(key))
        }
    }

    @Test
    fun layersAreOptionalButANumberWhenPresent() {
        assertEquals(6, MarianConfig.parse(json(), null).layers)
        assertEquals(null, MarianConfig.parse(json("decoder_layers"), null).layers)
        assertThrows(IllegalArgumentException::class.java) {
            MarianConfig.parse(json().replace("\"decoder_layers\":6", "\"decoder_layers\":\"six\""), null)
        }
    }

    @Test
    fun generationConfigOverridesConfigAndPadIsBanned() {
        val config = MarianConfig.parse(
            json(),
            """{"eos_token_id":2,"bad_words_ids":[[7,8]]}""",
        )
        assertEquals(2, config.eosId)
        assertEquals(512, config.dModel)
        assertEquals(58100, config.padId)
        assertEquals(listOf(7, 8, 58100), config.badWordIds.toList())
    }
}
