package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.quesel.Sha256
import org.quesel.core.queselocr.QueselOcrFileCheck
import org.quesel.core.queselocr.QueselOcrManifestEntry
import java.io.File
import java.io.IOException

class QueselOcrImportTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun publicationUsesTheVerifiedCopyEvenWhenTheSourceChanges() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = QueselOcrManifestEntry(src.length(), Sha256.of(src), "models/model")
        val result = QueselOcrImport.stageVerified(entry, src, dest) { part ->
            src.writeText("late")
            assertEquals(dest.parentFile, part.parentFile)
            assertTrue(part.renameTo(dest))
        }
        assertEquals(QueselOcrFileCheck.OK, result)
        assertEquals("good", dest.readText())
    }

    @Test fun rejectedInputIsNeverPublishedAndTemporaryFilesAreRemoved() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = QueselOcrManifestEntry(src.length(), Sha256.of(src), "models/model")
        fun stage() = QueselOcrImport.stageVerified(entry, src, dest) { error("unexpected publication") }
        src.writeText("oops")
        assertEquals(QueselOcrFileCheck.SHA, stage())
        assertTrue(dest.parentFile?.list()?.isEmpty() == true)
        src.writeText("x")
        assertEquals(QueselOcrFileCheck.SIZE, stage())
        src.delete()
        assertEquals(QueselOcrFileCheck.MISSING, stage())
        assertFalse(dest.exists())
    }

    @Test fun aFailedMoveLeavesNoStagingFile() {
        val src = folder.newFile("external").apply { writeText("good") }
        val dest = File(folder.root, "models/model")
        val entry = QueselOcrManifestEntry(src.length(), Sha256.of(src), "models/model")
        try {
            QueselOcrImport.stageVerified(entry, src, dest) { throw IOException("move failed") }
            error("move failure was lost")
        } catch (e: IOException) {
            assertEquals("move failed", e.message)
        }
        assertTrue(dest.parentFile?.list()?.isEmpty() == true)
    }
}
