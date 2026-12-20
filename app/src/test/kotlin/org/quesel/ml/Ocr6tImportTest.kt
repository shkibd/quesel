package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.quesel.Sha256
import org.quesel.core.ocr6t.Ocr6tFileCheck
import org.quesel.core.ocr6t.Ocr6tManifestEntry
import java.io.File
import java.io.IOException

class Ocr6tImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun publicationUsesTheVerifiedCopyEvenWhenTheSourceChanges() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = Ocr6tManifestEntry(src.length(), Sha256.of(src), "models/model")
        val result = Ocr6tImport.stageVerified(entry, src, dest) { part ->
            src.writeText("late")
            assertEquals(dest.parentFile, part.parentFile)
            assertTrue(part.renameTo(dest))
        }
        assertEquals(Ocr6tFileCheck.OK, result)
        assertEquals("good", dest.readText())
    }

    @Test fun rejectedInputIsNeverPublishedAndTemporaryFilesAreRemoved() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = Ocr6tManifestEntry(src.length(), Sha256.of(src), "models/model")
        fun stage() = Ocr6tImport.stageVerified(entry, src, dest) { error("unexpected publication") }
        src.writeText("oops")
        assertEquals(Ocr6tFileCheck.SHA, stage())
        assertTrue(dest.parentFile?.list()?.isEmpty() == true)
        src.writeText("x")
        assertEquals(Ocr6tFileCheck.SIZE, stage())
        src.delete()
        assertEquals(Ocr6tFileCheck.MISSING, stage())
        assertFalse(dest.exists())
    }

    @Test fun aFailedMoveLeavesNoStagingFile() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = Ocr6tManifestEntry(src.length(), Sha256.of(src), "models/model")
        try {
            Ocr6tImport.stageVerified(entry, src, dest) { throw IOException("move failed") }
            error("move failure was lost")
        } catch (e: IOException) {
            assertEquals("move failed", e.message)
        }
        assertTrue(dest.parentFile?.list()?.isEmpty() == true)
    }
}
