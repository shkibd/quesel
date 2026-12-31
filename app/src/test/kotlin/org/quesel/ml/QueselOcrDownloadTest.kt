package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.Sha256
import org.quesel.core.queselocr.QueselOcrArchive
import org.quesel.core.queselocr.QueselOcrManifestEntry
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.core.queselocr.QueselOcrRelease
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

    @Before fun setUp() { Prefs.sp.edit().clear().commit(); QueselOcr.modelRoot.deleteRecursively(); QueselOcrDownload.forgetSize() }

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
        QueselOcrDownload.want(setOf(QueselOcrPart.KOREAN))
        val korean = QueselOcrDownload.release.archivesOf(QueselOcrPart.KOREAN).sumOf { it.size }
        assertEquals(QueselOcrDownload.downloadSize(emptySet()) + korean, QueselOcrDownload.size())
        // An empty manifest, as an interrupted copy leaves it, is no installed set of 0 bytes.
        QueselOcr.modelRoot.mkdirs(); File(QueselOcr.modelRoot, "MANIFEST.tsv").writeText("")
        assertFalse(QueselOcrDownload.installed())
        assertEquals(QueselOcrDownload.downloadSize(), QueselOcrDownload.size())
    }

    private fun store(parts: Set<QueselOcrPart>) {
        val files = QueselOcrDownload.release.archives(parts).flatMap { it.files }
        for (f in files) File(QueselOcr.modelRoot, f.path).let {
            it.parentFile?.mkdirs(); it.writeText("x"); File(it.path + ".sha256").writeText(f.sha256)
        }
        File(QueselOcr.modelRoot, "MANIFEST.tsv").writeText(QueselOcrRelease.manifest(files))
    }

    @Test fun aSetFromBeforeThePartsKeepsAllOfThem() {
        store(QueselOcrPart.entries.toSet())
        QueselOcrDownload.adoptOldFolder(checkNotNull(QueselOcr.modelRoot.parentFile))
        assertEquals(QueselOcrPart.entries.toSet(), QueselOcrDownload.wanted)
        QueselOcrDownload.want(setOf(QueselOcrPart.GREEK))
        QueselOcrDownload.adoptOldFolder(checkNotNull(QueselOcr.modelRoot.parentFile))
        assertEquals("a choice made since stays", setOf(QueselOcrPart.GREEK), QueselOcrDownload.wanted)
    }

    @Test fun aNewPhoneStartsWithThePartsOfItsLanguages() {
        QueselOcrDownload.adoptOldFolder(folder.root)
        assertEquals(QueselOcrPart.suggested(phoneLanguages()), QueselOcrDownload.wanted)
    }

    @Test fun theScriptsClassicReadComeAlong() {
        Prefs.put("ocr_scripts", setOf("latin", "cyrillic", "cjk"))
        assertEquals(QueselOcrPart.suggested(phoneLanguages()) + QueselOcrPart.CYRILLIC, QueselOcrDownload.wanted)
        QueselOcrDownload.want(emptySet())
        assertEquals("a choice made since stays", emptySet<QueselOcrPart>(), QueselOcrDownload.wanted)
    }

    @Test fun droppingAPartRemovesItsFilesWithoutADownload() {
        store(setOf(QueselOcrPart.GREEK, QueselOcrPart.THAI))
        QueselOcrDownload.want(setOf(QueselOcrPart.GREEK))
        assertEquals(0L, QueselOcrDownload.missingSize())
        QueselOcrDownload.download(ModelInstaller.Job(QueselOcr.MODEL_DIR))
        assertEquals(setOf(QueselOcrPart.GREEK), QueselOcrDownload.installedParts())
        assertFalse(File(QueselOcr.modelRoot, "models/v5_packs_ip/ocr-thai").exists())
        assertTrue(QueselOcrDownload.installed())
        assertFalse("what is left out is no older release", QueselOcrDownload.outdated())
    }

    @Test fun aPartHasAnIdOfItsOwnAndComesWithTheSetsJob() {
        assertEquals(QueselOcrPart.THAI, QueselOcrDownload.part(QueselOcrDownload.id(QueselOcrPart.THAI)))
        assertEquals(QueselOcr.MODEL_DIR, Models.job("quesel-ocr:thai"))
        assertEquals("ocr-latin", Models.job("ocr-latin"))
        store(setOf(QueselOcrPart.THAI))
        assertTrue(Models.installed("quesel-ocr:thai"))
        assertFalse(Models.installed("quesel-ocr:greek"))
        Models.invalidate()
        assertEquals("the set counts once", 1, Models.snapshotBlocking().count)
    }
}
