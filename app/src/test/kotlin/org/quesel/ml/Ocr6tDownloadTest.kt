package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.quesel.Sha256
import org.quesel.core.ocr6t.Ocr6tArchive
import org.quesel.core.ocr6t.Ocr6tManifestEntry
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Ocr6tDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = File(folder.root, "ocr6t")

    private fun entry(path: String, text: String): Ocr6tManifestEntry {
        val f = folder.newFile().apply { writeText(text) }
        return Ocr6tManifestEntry(f.length(), Sha256.of(f), path)
    }

    private fun zip(vararg files: Pair<String, String>) = folder.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, text) in files) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
        }
    }

    private fun archive(vararg files: Ocr6tManifestEntry) = Ocr6tArchive("a.zip", 1, "", "models/a", files.toList())

    @Test fun storesTheListedFilesAndNothingElse() {
        val a = archive(entry("models/a/cfg.txt", "cfg"), entry("models/a/rec.bin", "weights"))
        Ocr6tDownload.unpack(a, zip("cfg.txt" to "cfg", "rec.bin" to "weights", "LICENSE" to "text", "../../evil" to "x"), root)
        assertEquals("weights", File(root, "models/a/rec.bin").readText())
        assertEquals(setOf("cfg.txt", "rec.bin"), root.walk().filter { it.isFile && !it.name.endsWith(".sha256") }.map { it.name }.toSet())
        assertTrue(a.files.all { ModelStamps.current(File(root, it.path), it.sha256) })
        assertFalse(File(folder.root.parentFile, "evil").exists())
    }

    @Test fun replacesAFileOfAnOlderRelease() {
        Ocr6tDownload.unpack(archive(entry("models/a/cfg.txt", "old")), zip("cfg.txt" to "old"), root)
        Ocr6tDownload.unpack(archive(entry("models/a/cfg.txt", "new")), zip("cfg.txt" to "new"), root)
        assertEquals("new", File(root, "models/a/cfg.txt").readText())
    }

    @Test fun refusesAFileThatIsNotTheListedOne() {
        val a = archive(entry("models/a/cfg.txt", "good"))
        for (text in listOf("evil", "good and more", "go"))
            assertThrows(text, SecurityException::class.java) { Ocr6tDownload.unpack(a, zip("cfg.txt" to text), root) }
        assertThrows(IOException::class.java) { Ocr6tDownload.unpack(a, zip("other.txt" to "good"), root) }
        assertFalse(File(root, "models/a/cfg.txt").exists())
    }

    @Test fun theSizeShownBeforeADownloadIsTheDownloads() {
        Ocr6tDownload.forgetSize()
        assertEquals(Ocr6tDownload.release.archives.sumOf { it.size }, Ocr6tDownload.cachedSize())
    }
}
