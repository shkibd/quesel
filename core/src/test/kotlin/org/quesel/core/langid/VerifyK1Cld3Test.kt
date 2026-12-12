package org.quesel.core.langid

import java.io.File
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assume
import org.junit.Test
import org.quesel.core.json.MiniJson

/**
 * Differential test for the rewritten Features.scores and Cld3 identify/rank: results must be
 * identical to the implementation at 421d694, with floats compared by their raw bits and lists
 * by language, probability bits, reliability and order. The old code is copied verbatim in
 * VerifyK1OldFeatures.kt and VerifyK1OldCld3.kt.
 */
class VerifyK1Cld3Test {
    private companion object {
        val modelPath: String? = System.getProperty("quesel.langidAsset")
        val loaded: Cld3Model? by lazy {
            val file = modelPath?.let { File(it) }
            if (file != null && file.isFile) file.inputStream().use { Cld3Model.read(it) } else null
        }

        val alphabets = arrayOf(
            "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 .,!?",
            "абвгдеёжзийклмнопрстуфхцчшщъыьэюяАБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ ",
            "αβγδεζηθικλμνξοπρστυφχψωΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡΣΤΥΦΧΨΩ ",
            "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生",
            "ابتثجحخدذرزسشصضطظعغفقكلمنهوي ",
            "אבגדהוזחטיכלמנסעפצקרשת ",
            "अआइईउऊऋएऐओऔकखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसह ",
            "กขฃคฅฆงจฉชซฌญฎฏฐฑฒณดตถทธนบปผฝพฟภมยรลวศษสหฬอฮ ",
            "😀😃😄😁😆😅😂🤣😊😇🙂🙃😉 ",
            "0123456789 .,;:!?()[]{}<>+-*/=@#\$%^&*",
        )
    }

    private fun modelOrSkip(): Cld3Model {
        val file = modelPath?.let { File(it) }
        Assume.assumeTrue("CLD3 model asset is missing: $modelPath", file != null && file.isFile)
        return requireNotNull(loaded) { "CLD3 model could not be loaded from $modelPath" }
    }

    private fun compareScores(model: Cld3Model, bytes: ByteArray, label: String) {
        val old: Any = try {
            K1OldFeatures.scores(model, bytes)
        } catch (e: Exception) {
            e.javaClass
        }
        val new: Any = try {
            Features.scores(model, bytes)
        } catch (e: Exception) {
            e.javaClass
        }
        if (old !is FloatArray || new !is FloatArray) {
            assertEquals("$label: one implementation threw", old, new)
            return
        }
        assertEquals("$label: score array length", old.size, new.size)
        for (index in old.indices) {
            val expected = java.lang.Float.floatToRawIntBits(old[index])
            val actual = java.lang.Float.floatToRawIntBits(new[index])
            if (expected != actual) {
                assertEquals("$label: score[$index] old=${old[index]} new=${new[index]} bytes=${hex(bytes)}", expected, actual)
            }
        }
    }

    private fun compareGuesses(old: List<Guess>, new: List<Guess>, label: String) {
        assertEquals("$label: list size", old.size, new.size)
        for (index in old.indices) {
            val a = old[index]
            val b = new[index]
            assertEquals("$label[$index]: language", a.language, b.language)
            assertEquals(
                "$label[$index]: probability old=${a.probability} new=${b.probability}",
                java.lang.Float.floatToRawIntBits(a.probability),
                java.lang.Float.floatToRawIntBits(b.probability),
            )
            assertEquals("$label[$index]: reliable", a.reliable, b.reliable)
        }
    }

    private fun hex(bytes: ByteArray): String {
        if (bytes.size > 64) return "size=${bytes.size}"
        val builder = StringBuilder(bytes.size * 2)
        for (b in bytes) builder.append(String.format("%02x", b.toInt() and 0xff))
        return builder.toString()
    }

    private fun describe(text: String): String {
        val head = text.take(24).replace("\n", "\\n").replace("\r", "\\r")
        return "len=${text.length} head=$head"
    }

    // ---- hand-picked texts ----

    private fun textsForScripts(): List<String> = listOf(
        "",
        " ",
        "\n\t\r",
        "1234567890",
        "0123456789 .,;:!?()[]{}",
        "!!!???...",
        "A",
        "a",
        "I",
        "i",
        "İ",
        "ı",
        "ß",
        "ẞ",
        "SS",
        "İSTANBUL",
        "istanbul",
        "Iğdır",
        "ığdır",
        "The quick brown fox jumps over the lazy dog.",
        "Hello world, this is a test of language identification.",
        "Привет, мир! Это проверка определения языка.",
        "Съешь же ещё этих мягких французских булок, да выпей чаю.",
        "Γειά σου Κόσμε, αυτό είναι ένα τεστ.",
        "Ελληνικά κείμενα για δοκιμή.",
        "你好世界，这是一个语言识别测试。",
        "繁體中文測試文字。",
        "日本語のテキストです。これはテストです。",
        "한국어 텍스트입니다. 이것은 테스트입니다.",
        "مرحبا بالعالم، هذا اختبار.",
        "שלום עולם, זהו מבחן.",
        "नमस्ते दुनिया, यह एक परीक्षण है।",
        "สวัสดีชาวโลก นี่คือการทดสอบ",
        "😀😃😄😁😆😅",
        "👍🏽👨‍👩‍👧‍👦🇩🇪🇫🇷",
        "𝔘𝔫𝔦𝔠𝔬𝔡𝔢 𝔱𝔢𝔵𝔱",
        "a😀b",
        "Hello Привет 你好 مرحبا שלום नमस्ते สวัสดี 😀 123",
        "abcПриветΑθήνα世界",
        "Latin Ελληνικά Кириллица 中文 العربية עברית हिन्दी ไทย",
        // Equal byte counts per script span: identify() breaks the byteSum tie by language code.
        "a".repeat(30) + "Ж".repeat(15),
        "a".repeat(30) + "Ω".repeat(15),
        "a".repeat(30) + "ا".repeat(15),
        "a".repeat(30) + "א".repeat(15),
        "a".repeat(30) + "ก".repeat(10),
        "a".repeat(30) + "न".repeat(10),
        "a".repeat(30) + "Ж".repeat(15) + "Ω".repeat(15) + "ا".repeat(15),
        "İIıi ßẞ SS ss",
        "ΣΣσς",
        "àéîõü ÀÉÎÕÜ",
        "Ĳĳ Œœ Ææ Øø Åå",
        "Straße STRASSE straße",
        "ıIİi",
        "A".repeat(64),
        "a".repeat(1000),
        "ab".repeat(500),
        "市".repeat(500),
        "😀".repeat(200),
        " ".repeat(1000),
        "a ".repeat(500),
        "0".repeat(1000),
    )

    private fun longTexts(): List<Pair<String, String>> {
        val latin = "The quick brown fox jumps over the lazy dog. Pack my box with five dozen liquor jugs. "
        val mixed = "Hello Мир 世界 مرحبا שלום नमस्ते สวัสดี 😀 "
        return listOf(
            "latin 6000" to latin.repeat(6000 / latin.length + 1).take(6000),
            "e-acute 5000 chars" to "é".repeat(5000),
            "e-acute 5001 chars" to "é".repeat(5001),
            "ascii 9999 plus emoji" to "a".repeat(9999) + "😀" + "b".repeat(10),
            "ascii 10000" to "a".repeat(10000),
            "ascii 10001" to "a".repeat(10001),
            "cjk 4000 chars" to "中文".repeat(2000),
            "emoji 3000" to "😀".repeat(3000),
            "cyrillic 6000" to "Ж".repeat(6000),
            "mixed 6000" to mixed.repeat(6000 / mixed.length + 1).take(6000),
            "repeated char 8000" to "x".repeat(8000),
            "spaces 9000" to " ".repeat(9000),
            "digits 7000" to "1234567890".repeat(700).take(7000),
        )
    }

    @Test
    fun `hand picked scripts match old for every topN`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        val topNs = listOf(1, 3, 32, model.languageCount, model.languageCount + 3, 256)
        for (text in textsForScripts()) {
            for (topN in topNs) {
                compareGuesses(old.identify(text, topN), new.identify(text, topN), "identify topN=$topN ${describe(text)}")
                compareGuesses(old.rank(text, topN), new.rank(text, topN), "rank topN=$topN ${describe(text)}")
            }
        }
    }

    @Test
    fun `empty texts and non-positive topN match old`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        for (text in listOf("", " ", "\n", "\u0000", "\u0001\u0002", "\uD800", "\uDC00x")) {
            for (topN in listOf(1, 3, 32, model.languageCount + 2, 500)) {
                compareGuesses(old.identify(text, topN), new.identify(text, topN), "identify empty-ish topN=$topN ${describe(text)}")
                compareGuesses(old.rank(text, topN), new.rank(text, topN), "rank empty-ish topN=$topN ${describe(text)}")
            }
        }
        for (topN in listOf(0, -1, -7, Int.MIN_VALUE)) {
            compareGuesses(old.identify("hello", topN), new.identify("hello", topN), "identify topN=$topN")
            compareGuesses(old.rank("hello", topN), new.rank("hello", topN), "rank topN=$topN")
        }
    }

    @Test
    fun `very long texts match old`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        for ((name, text) in longTexts()) {
            for (topN in listOf(1, 3, 32, model.languageCount + 1)) {
                compareGuesses(old.identify(text, topN), new.identify(text, topN), "identify long $name topN=$topN")
                compareGuesses(old.rank(text, topN), new.rank(text, topN), "rank long $name topN=$topN")
            }
        }
    }

    @Test
    fun `fixture texts match old`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        val stream = javaClass.getResourceAsStream("/langid/cld3-reference.jsonl")
        Assume.assumeTrue("CLD3 reference fixture is missing", stream != null)
        val input = stream ?: return
        var lines = 0
        input.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.forEachLine { line ->
                if (line.isBlank()) return@forEachLine
                @Suppress("UNCHECKED_CAST")
                val row = MiniJson.parse(line) as Map<String, Any?>
                val text = row["text"] as String
                compareScores(model, text.toByteArray(Charsets.UTF_8), "fixture scores line=$lines")
                for (topN in listOf(1, 3, 32)) {
                    compareGuesses(old.identify(text, topN), new.identify(text, topN), "fixture identify line=$lines topN=$topN")
                    compareGuesses(old.rank(text, topN), new.rank(text, topN), "fixture rank line=$lines topN=$topN")
                }
                lines++
            }
        }
        Assume.assumeTrue("CLD3 reference fixture had no entries", lines > 0)
    }

    // ---- seeded random inputs ----

    @Test
    fun `features scores match old on random bytes`() {
        val model = modelOrSkip()
        val r = Random(0x4B31_1000L)
        repeat(10_000) { i ->
            val bytes = randomBytes(r)
            compareScores(model, bytes, "features random case=$i size=${bytes.size}")
        }
    }

    @Test
    fun `features scores match old on script texts and invalid bytes`() {
        val model = modelOrSkip()
        for (text in textsForScripts() + longTexts().map { it.second }) {
            compareScores(model, text.toByteArray(Charsets.UTF_8), "features text ${describe(text)}")
        }
        val invalid = listOf(
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xC0.toByte()),
            byteArrayOf(0xC1.toByte(), 0xBF.toByte()),
            byteArrayOf(0xE4.toByte(), 0xB8.toByte()),
            byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0, 0, 0, 'a'.code.toByte(), 0),
            ByteArray(0),
        )
        for (bytes in invalid) compareScores(model, bytes, "features invalid ${hex(bytes)}")
    }

    @Test
    fun `identify matches old on random texts`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        val r = Random(0x4B31_1001L)
        repeat(10_000) { i ->
            val text = randomText(r)
            val topN = when (i % 7) {
                0 -> 1
                1, 2, 3 -> 3
                4 -> 32
                5 -> model.languageCount
                else -> 200
            }
            compareGuesses(old.identify(text, topN), new.identify(text, topN), "random identify case=$i topN=$topN ${describe(text)}")
        }
    }

    @Test
    fun `rank matches old on random texts`() {
        val model = modelOrSkip()
        val old = K1OldCld3(model)
        val new = Cld3(model)
        val r = Random(0x4B31_1002L)
        repeat(10_000) { i ->
            val text = randomText(r)
            val topN = when (i % 6) {
                0 -> 1
                1, 2, 3 -> 3
                4 -> 32
                else -> model.languageCount + 5
            }
            compareGuesses(old.rank(text, topN), new.rank(text, topN), "random rank case=$i topN=$topN ${describe(text)}")
        }
    }

    private fun randomText(r: Random): String {
        val alphabet = alphabets[r.nextInt(alphabets.size)]
        val length = when (r.nextInt(20)) {
            0 -> 0
            1, 2 -> 1 + r.nextInt(8)
            3, 4, 5, 6 -> 9 + r.nextInt(56)
            7, 8, 9, 10, 11, 12 -> 65 + r.nextInt(256)
            13, 14, 15, 16 -> 321 + r.nextInt(480)
            17, 18 -> 801 + r.nextInt(800)
            else -> 1601 + r.nextInt(1400)
        }
        val builder = StringBuilder(length * 2)
        for (i in 0 until length) builder.append(alphabet[r.nextInt(alphabet.length)])
        if (r.nextInt(6) == 0) {
            val other = alphabets[r.nextInt(alphabets.size)]
            repeat(1 + r.nextInt(32)) { builder.append(other[r.nextInt(other.length)]) }
        }
        if (r.nextInt(10) == 0) builder.append(" done")
        return builder.toString()
    }

    private fun randomBytes(r: Random): ByteArray {
        val mode = r.nextInt(5)
        if (mode == 3) {
            val encoded = randomText(r).toByteArray(Charsets.UTF_8)
            return if (encoded.size > 4096) encoded.copyOf(4096) else encoded
        }
        val size = when (r.nextInt(20)) {
            0 -> 0
            1, 2, 3, 4, 5 -> 1 + r.nextInt(16)
            6, 7, 8, 9, 10, 11, 12 -> 17 + r.nextInt(112)
            13, 14, 15, 16, 17 -> 129 + r.nextInt(384)
            18 -> 513 + r.nextInt(512)
            else -> 1025 + r.nextInt(3072)
        }
        val bytes = ByteArray(size)
        when (mode) {
            0 -> r.nextBytes(bytes)
            1 -> {
                val alphabet = "abcdefghijklmnopqrstuvwxyz ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789.,!?".toByteArray()
                for (i in bytes.indices) bytes[i] = alphabet[r.nextInt(alphabet.size)]
            }
            2 -> for (i in bytes.indices) bytes[i] = r.nextInt(256).toByte()
            else -> for (i in bytes.indices) {
                bytes[i] = when (r.nextInt(6)) {
                    0 -> (0x80 + r.nextInt(0x40)).toByte()
                    1 -> (0xC0 + r.nextInt(0x40)).toByte()
                    2 -> (0xE0 + r.nextInt(0x30)).toByte()
                    3 -> (0xF0 + r.nextInt(0x10)).toByte()
                    4 -> 0
                    else -> r.nextInt(256).toByte()
                }
            }
        }
        return bytes
    }
}
