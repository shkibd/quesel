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
        assertEquals(30L, r.downloadSize)
        val thai = r.archives[1]
        assertEquals("https://host.example/v1/tess__thai.zip", r.url(thai))
        assertEquals("a.bin", thai.entryName(thai.files[0]))
        assertEquals("the installed manifest lists the same files",
            r.files.map { it.path }, QueselOcrManifest.parse(r.manifest()).map { it.path })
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
}
