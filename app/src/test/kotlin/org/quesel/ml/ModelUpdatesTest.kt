package org.quesel.ml

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.Prefs
import org.quesel.capture.Triggers
import org.quesel.core.queselocr.QueselOcrRelease
import org.quesel.core.settings.OcrEngine
import org.quesel.ui.SetupNews
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What an app update does with the settings and models of the version before it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelUpdatesTest {
    private val root get() = File(Models.dir("x").path).parentFile

    @Before fun setUp() { Prefs.sp.edit().clear().commit(); root?.deleteRecursively(); Models.invalidate() }
    @After fun tearDown() { root?.deleteRecursively(); Models.invalidate() }

    /** A model file with the stamp of the checksum it was stored with. */
    private fun store(id: String, name: String, sha: String) {
        val f = File(Models.dir(id), name)
        f.parentFile?.mkdirs(); f.writeText("model"); File(f.path + ".sha256").writeText(sha)
    }

    private fun install(id: String) = checkNotNull(Models.pack(id)).files.forEach { store(id, it.name, it.sha256) }

    private fun found(): List<Pair<String, ModelUpdates.Kind>> { Models.invalidate(); return ModelUpdates.find().map { it.ids.joinToString() to it.kind } }

    @Test fun aTriggerStripIsHiddenAtFirstAndStaysVisibleAfterAnUpdate() {
        Prefs.migrate(fresh = true); Triggers.migrate()
        assertFalse("a new install", Triggers.all.single().visible)
        Prefs.sp.edit().clear().putString(Triggers.KEY, "1,2").putBoolean("trig_2_visible", false).commit()
        Prefs.migrate()
        assertEquals("an update keeps what was seen and what was hidden", listOf(true, false), Triggers.all.map { it.visible })
        assertFalse("one added later", Triggers.add().visible)
        Prefs.sp.edit().remove("trig_1_visible").commit(); Prefs.migrate()
        assertFalse("only the first start after the update writes it down", Triggers.all.first().visible)
    }

    @Test fun anUpdateKeepsTheSettingsPointsToQuickSetupAndOffersTheNewTextRecognition() {
        Prefs.sp.edit().putBoolean("pre_read", false).putString("ocr_engine", OcrEngine.CLASSIC.wire).commit()
        ModelUpdates.appStarted(fresh = false)
        assertFalse("the user's choice stays", Prefs.preRead)
        assertEquals(OcrEngine.CLASSIC, Prefs.ocrEngine)
        assertEquals(listOf(QueselOcr.MODEL_DIR to ModelUpdates.Kind.SUCCESSOR), found())
        assertTrue("the start page marks the quick setup", SetupNews.pending)
        SetupNews.seen()
        ModelUpdates.appStarted(fresh = false)
        assertFalse(SetupNews.pending)
    }

    @Test fun aNewInstallIsLeftAsItIs() {
        ModelUpdates.appStarted(fresh = true)
        assertFalse(Prefs.sp.contains("pre_read"))
        assertFalse("everything is new to a new user", SetupNews.pending)
        assertEquals(emptyList<Any>(), found())
    }

    @Test fun theOldObjectModelGoesAndItsSuccessorIsOfferedUntilDeclined() {
        store("select-picodet", "model.onnx", "00")
        ModelUpdates.noteOldModels(); Models.prune()
        assertFalse(Models.dir("select-picodet").exists())
        assertEquals(listOf(Outlines.PACK to ModelUpdates.Kind.SUCCESSOR), found())
        ModelUpdates.decline(ModelUpdates.find().single())
        assertEquals(emptyList<Any>(), found())
    }

    @Test fun aModelInAnOlderVersionIsOfferedAndAHalfDownloadedOneIsNot() {
        val pack = checkNotNull(Models.pack("ocr-latin"))
        store(pack.id, pack.files[0].name, pack.files[0].sha256)
        assertEquals("a download stopped halfway", emptyList<Any>(), found())
        store(pack.id, pack.files[0].name, "00")
        assertEquals(listOf(pack.id to ModelUpdates.Kind.OUTDATED), found())
        install(pack.id)
        assertEquals("the new version is there", emptyList<Any>(), found())
    }

    @Test fun onceTheNewTextRecognitionIsThereItReadsAndTheOldModelsCanGo() {
        Prefs.put("ocr_engine", OcrEngine.CLASSIC.wire)
        ModelUpdates.appStarted(fresh = false)
        install("ocr-det"); install("ocr-latin")
        for (f in QueselOcrDownload.release.files) store(QueselOcr.MODEL_DIR, f.path, f.sha256)
        File(Models.dir(QueselOcr.MODEL_DIR), "MANIFEST.tsv").writeText(QueselOcrRelease.manifest(QueselOcrDownload.release.files))
        ModelUpdates.installed(QueselOcr.MODEL_DIR)
        assertEquals(OcrEngine.QUESEL_OCR, Prefs.ocrEngine)
        assertEquals(listOf("ocr-det, ocr-latin" to ModelUpdates.Kind.UNUSED), found())
        assertEquals("nothing newer", 0, ModelUpdates.count())
        store(QueselOcr.MODEL_DIR, QueselOcrDownload.release.files[0].path, "00")
        assertEquals(listOf(QueselOcr.MODEL_DIR to ModelUpdates.Kind.OUTDATED), found())
    }
}
