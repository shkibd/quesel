package org.quesel.core.queselocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class QueselOcrReleaseTest {
    private val sha = "a".repeat(64)
    private val head = "release\thttps://host.example/v1/"
    private val profiles = "zip\t10\t$sha\tprofiles.zip\tprofiles\n5\t$sha\tprofiles/best.txt"
    private val tess = "zip\t20\t$sha\ttess__thai.zip\tmodels/tess/thai\n7\t$sha\tmodels/tess/thai/a.bin\n8\t$sha\tmodels/tess/thai/b.bin"

    @Test
    fun listsArchivesWithTheirFiles() {
        val r = QueselOcrRelease.parse("$head\n$profiles\n$tess\n")
        assertEquals(listOf(1, 2), r.archives.map { it.files.size })
        assertEquals(30L, r.archives.sumOf { it.size })
        val thai = r.archives[1]
        assertEquals("https://host.example/v1/tess__thai.zip", r.url(thai))
        assertEquals("a.bin", thai.entryName(thai.files[0]))
        assertEquals("the installed manifest lists the same files",
            r.files.map { it.path }, QueselOcrManifest.parse(QueselOcrRelease.manifest(r.files)).map { it.path })
    }

    @Test
    fun refusesWhatCouldStoreAFileElsewhere() {
        for (bad in listOf(
            profiles, "release\thttp://host.example/\n$profiles", head, "$head\n5\t$sha\tprofiles/best.txt",
            "$head\nzip\t10\t$sha\tprofiles.zip\tprofiles", "$head\nzip\t10\t$sha\t../p.zip\tprofiles\n5\t$sha\tprofiles/best.txt",
            "$head\nzip\t10\tshort\tp.zip\tprofiles\n5\t$sha\tprofiles/best.txt",
            "$head\nzip\t10\t$sha\tp.zip\tprofiles\n5\t$sha\tmodels/best.txt",
            "$head\nzip\t10\t$sha\tp.zip\tprofiles\n5\t$sha\tprofiles/../best.txt", "$head\n$profiles\n$profiles",
        )) assertThrows(bad, IllegalArgumentException::class.java) { QueselOcrRelease.parse(bad) }
    }

    @Test
    fun theListInTheAppHoldsEveryProfileAndWhatTheEngineNeeds() {
        val r = QueselOcrRelease.parse(File("../app/src/main/assets/quesel-ocr-models.tsv").readText())
        val paths = r.files.map { it.path }
        for (p in listOf("fast", "best", "accurate")) assertTrue(p, "profiles/$p.txt" in paths)
        for (d in QueselOcrBridge.REQUIRED_MODEL_DIRS) assertTrue(d, paths.any { it.startsWith("models/$d/") })
        assertTrue("a release's files never change: ${r.baseUrl}", Regex("https://github\\.com/.+/releases/download/[^/]+/").matches(r.baseUrl))
    }

    @Test
    fun everyPartIsInTheListAndNothingIsInTwo() {
        val r = QueselOcrRelease.parse(File("../app/src/main/assets/quesel-ocr-models.tsv").readText())
        for (p in QueselOcrPart.entries) assertEquals(p.id, p.folders.map { "models/$it" }.toSet(), r.archivesOf(p).map { it.folder }.toSet())
        assertEquals(r.archives.size, (listOf(null) + QueselOcrPart.entries).sumOf { r.archivesOf(it).size })
        assertEquals(r.archives, r.archives(QueselOcrPart.entries.toSet()))
        val base = r.archives(emptySet())
        assertEquals(base, r.archivesOf(null))
        for (d in QueselOcrBridge.REQUIRED_MODEL_DIRS + "v5_packs_ip/ocr-latin" + "v6_small_rec_fg") assertTrue(d, base.any { it.folder == "models/$d" })
        assertTrue("without the scripts it is well under half of that", r.archives(setOf(QueselOcrPart.PHOTOS)).sumOf { it.size } * 2 < r.archives.sumOf { it.size })
    }

    @Test
    fun thePartsFollowTheLanguagesOfThePhone() {
        assertEquals(emptySet<QueselOcrPart>(), QueselOcrPart.of(listOf("en", "ja", "zh-Hant")))
        assertEquals(setOf(QueselOcrPart.CYRILLIC, QueselOcrPart.HEBREW), QueselOcrPart.of(listOf("uk", "he")))
        assertEquals("every script to begin with", QueselOcrPart.entries - QueselOcrPart.SIDEWAYS, QueselOcrPart.suggested.toList())
        assertEquals(setOf(QueselOcrPart.KOREAN), QueselOcrPart.scriptsOf(listOf("v5_packs_ip/ocr-korean", "lex_ar_v1", "ckb28_rec", "v6_small_rec_side_v3")))
        assertEquals(setOf(QueselOcrPart.GREEK), QueselOcrPart.known(listOf("greek", "gone")))
    }

    @Test
    fun aScriptIsOfferedOnlyWhenTheReadingCameOutPoor() {
        val greek = listOf("v5_packs_ip/ocr-greek", "lex_ar_v1"); val thai = "v5_packs_ip/ocr-thai"
        assertEquals(setOf(QueselOcrPart.GREEK), QueselOcrPart.needed(greek, listOf(.88f, .92f, .87f)))
        assertEquals("one odd line on an English screen", emptySet<Any>(), QueselOcrPart.needed(greek, listOf(1f, .99f, .86f, .99f, 1f)))
        assertEquals("a page that looks like several scripts at once", emptySet<Any>(), QueselOcrPart.needed(greek + thai, listOf(.8f, .85f)))
        assertEquals("nothing read", setOf(QueselOcrPart.GREEK, QueselOcrPart.THAI), QueselOcrPart.needed(greek + thai, emptyList()))
        assertEquals(emptySet<Any>(), QueselOcrPart.needed(listOf("lex_ar_v1", "v6_small_rec_side_v3"), emptyList()))
    }
}
