package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.Sha256
import org.quesel.core.queselocr.QueselOcrArchive
import org.quesel.core.queselocr.QueselOcrManifestEntry
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueselOcrDownloadTest {
    @get:Rule val folder = TemporaryFolder()
    private val root get() = File(folder.root, "quesel-ocr")

    private fun entry(path: String, text: String): QueselOcrManifestEntry {
        val f = folder.newFile().apply { writeText(text) }
        return QueselOcrManifestEntry(f.length(), Sha256.of(f), path)
    }

    private fun zip(vararg files: Pair<String, String>) = folder.newFile().also { f ->
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, text) in files) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() }
        }
    }

    private fun archive(vararg files: QueselOcrManifestEntry) = QueselOcrArchive("a.zip", 1, "", "models/a", files.toList())

    @Test fun storesTheListedFilesAndNothingElse() {
        val a = archive(entry("models/a/cfg.txt", "cfg"), entry("models/a/rec.bin", "weights"))
        QueselOcrDownload.unpack(a, zip("cfg.txt" to "cfg", "rec.bin" to "weights", "LICENSE" to "text", "../../evil" to "x"), root)
        assertEquals("weights", File(root, "models/a/rec.bin").readText())
        assertEquals(setOf("cfg.txt", "rec.bin"), root.walk().filter { it.isFile && !it.name.endsWith(".sha256") }.map { it.name }.toSet())
        assertTrue(a.files.all { ModelStamps.current(File(root, it.path), it.sha256) })
        assertFalse(File(folder.root.parentFile, "evil").exists())
    }

    @Test fun replacesAFileOfAnOlderRelease() {
        QueselOcrDownload.unpack(archive(entry("models/a/cfg.txt", "old")), zip("cfg.txt" to "old"), root)
        QueselOcrDownload.unpack(archive(entry("models/a/cfg.txt", "new")), zip("cfg.txt" to "new"), root)
        assertEquals("new", File(root, "models/a/cfg.txt").readText())
    }

    @Test fun refusesAFileThatIsNotTheListedOne() {
        val a = archive(entry("models/a/cfg.txt", "good"))
        for (text in listOf("evil", "good and more", "go"))
            assertThrows(text, SecurityException::class.java) { QueselOcrDownload.unpack(a, zip("cfg.txt" to text), root) }
        assertThrows(IOException::class.java) { QueselOcrDownload.unpack(a, zip("other.txt" to "good"), root) }
        assertFalse(File(root, "models/a/cfg.txt").exists())
    }

    @Test fun aFolderOfTheOldNameIsTakenOverWithoutItsManifest() {
        val old = File(folder.root, "ocr6t/models/a").apply { mkdirs() }
        File(old, "rec.bin").writeText("weights")
        File(folder.root, "ocr6t/MANIFEST.tsv").writeText("7\tx\tmodels/a/rec.bin\n")
        QueselOcrDownload.adoptOldFolder(folder.root)
        assertEquals("weights", File(root, "models/a/rec.bin").readText())
        assertFalse(File(root, "MANIFEST.tsv").exists())
        assertFalse(File(folder.root, "ocr6t").exists())
        QueselOcrDownload.adoptOldFolder(folder.root) // nothing left to do
        assertTrue(root.isDirectory)
    }

    @Test fun theOldEngineNameIsRenamedInTheSettings() {
        Prefs.put("ocr_engine", "ocr6t")
        Prefs.migrate()
        assertEquals("quesel-ocr", Prefs.sp.getString("ocr_engine", null))
    }

    @Test fun theSizeShownBeforeADownloadIsTheDownloads() {
        QueselOcrDownload.forgetSize()
        assertEquals(QueselOcrDownload.release.archives.sumOf { it.size }, QueselOcrDownload.cachedSize())
    }
}
