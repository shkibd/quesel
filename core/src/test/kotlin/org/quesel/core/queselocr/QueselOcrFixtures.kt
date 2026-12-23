package org.quesel.core.queselocr

import java.io.File
import org.junit.Assume.assumeTrue
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Fixtures

/** Fixture access for Quesel OCR tests: every opened fixture file is Assume-guarded. */
internal object QueselOcrFixtures {
    private val root: File get() = File(Fixtures.root, "quesel-ocr")

    fun assumeFile(relative: String): File {
        val file = File(root, relative)
        assumeTrue("missing fixture: quesel-ocr/$relative", file.isFile)
        return file
    }

    fun assumeDir(relative: String): File {
        val dir = File(root, relative)
        assumeTrue("missing fixture directory: quesel-ocr/$relative", dir.isDirectory)
        return dir
    }

    /** Skips on a partial fixture tree: MANIFEST.tsv names every model file. */
    fun assumeModels(): File {
        val manifest = assumeFile("MANIFEST.tsv")
        val missing = manifest.readLines().filter { it.isNotBlank() }.mapNotNull { line ->
            val path = line.split('\t').getOrNull(2) ?: return@mapNotNull null
            path.takeIf { !File(root, it).isFile }
        }
        assumeTrue(
            "incomplete Quesel OCR model fixture: ${missing.take(5).joinToString()}",
            missing.isEmpty(),
        )
        return assumeDir("models")
    }

    /** The fixture files common to both host builds (not the shim itself). */
    fun assumeBaseFixtures() {
        assumeFile("MANIFEST.tsv")
        assumeDir("models")
        assumeDir("profiles")
        assumeDir("parity")
    }

    /** Loads the pinned production host shim and its libncnn.so; skips when missing. */
    fun assumeLoaded() {
        val shim = assumeFile("libquesel_ocr.so")
        val ncnn = assumeFile("libncnn.so")
        assumeFile("libncnn.so.1")
        QueselOcrJni.ensureLoaded(shim, ncnn)
    }

    fun loadImage(name: String): ArgbImage {
        assumeFile("parity/$name")
        return Fixtures.loadImage("quesel-ocr/parity/$name")
    }
}
