package org.quesel.core.json

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import java.io.File

class MiniJsonTest {

    @Test
    fun parsesScalars() {
        assertEquals(0L, MiniJson.parse("0"))
        assertEquals(-42L, MiniJson.parse("-42"))
        assertEquals(3.5, MiniJson.parse("3.5") as Double, 0.0)
        assertEquals(1000.0, MiniJson.parse("1e3") as Double, 0.0)
        assertEquals("text", MiniJson.parse("\"text\""))
        assertEquals(true, MiniJson.parse("true"))
        assertEquals(false, MiniJson.parse("false"))
        assertNull(MiniJson.parse("null"))
    }

    @Test
    fun parsesEscapes() {
        val value = MiniJson.parse(
            """
            {"s":"quote:\" backslash:\\ slash:\/ tab:\t newline:\n return:\r back:\b form:\f",
             "u":"\u0041\u00e4\uD83D\uDE00"}
            """.trimIndent()
        ) as Map<*, *>
        assertEquals("quote:\" backslash:\\ slash:/ tab:\t newline:\n return:\r back:\b form:\u000C", value["s"])
        assertEquals("A\u00e4\uD83D\uDE00", value["u"])
    }

    @Test
    fun parsesNestedStructures() {
        val value = MiniJson.parse("""{"a":[1,{"b":[true,null,"x"]}],"c":{}}""") as Map<*, *>
        val a = value["a"] as List<*>
        assertEquals(1L, a[0])
        val inner = (a[1] as Map<*, *>)["b"] as List<*>
        assertEquals(true, inner[0])
        assertNull(inner[1])
        assertEquals("x", inner[2])
        assertTrue((value["c"] as Map<*, *>).isEmpty())
    }

    @Test
    fun parsesVocabJson() {
        val file = File(
            System.getProperty("quesel.fixtures") ?: "core/fixtures",
            "mt-de-en/vocab.json",
        )
        Assume.assumeTrue("missing $file", file.isFile)

        val text = file.readText()
        MiniJson.parse(text) // warm-up
        MiniJson.parse(text)
        val started = System.nanoTime()
        val parsed = MiniJson.parse(text) as Map<*, *>
        val elapsedMs = (System.nanoTime() - started) / 1_000_000.0

        assertEquals(58101, parsed.size)
        assertEquals(0L, parsed["</s>"])
        assertEquals(1L, parsed["<unk>"])
        assertEquals(58100L, parsed["<pad>"])
        assertEquals(11918L, parsed["\u2581Hallo"])
        // Informational only: a wall-clock bound measures the machine, not the parser.
        println("MiniJson: vocab.json parsed in %.1f ms".format(elapsedMs))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTrailingGarbage() {
        MiniJson.parse("{} x")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDeepNestingWithoutOverflow() {
        MiniJson.parse("[".repeat(100_000))
    }

    @Test
    fun acceptsModerateNesting() {
        assertEquals(1L, (1..63).fold(MiniJson.parse("[".repeat(63) + "1" + "]".repeat(63))) { v, _ -> (v as List<*>)[0] })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonFiniteNumbers() {
        MiniJson.parse("1e999")
    }
}
