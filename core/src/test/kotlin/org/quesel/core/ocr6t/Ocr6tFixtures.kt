package org.quesel.core.ocr6t

import java.io.File
import org.junit.Assume.assumeTrue
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.Fixtures

/** Fixture access for ocr6t tests: every opened fixture file is Assume-guarded. */
internal object Ocr6tFixtures {
    private val root: File get() = File(Fixtures.root, "ocr6t")

    fun assumeFile(relative: String): File {
        val file = File(root, relative)
        assumeTrue("missing fixture: ocr6t/$relative", file.isFile)
        return file
    }

    fun assumeDir(relative: String): File {
        val dir = File(root, relative)
        assumeTrue("missing fixture directory: ocr6t/$relative", dir.isDirectory)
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
            "incomplete ocr6t model fixture: ${missing.take(5).joinToString()}",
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
        val shim = assumeFile("libquesel_ocr6t.so")
        val ncnn = assumeFile("libncnn.so")
        assumeFile("libncnn.so.1")
        Ocr6tJni.ensureLoaded(shim, ncnn)
    }

    fun loadImage(name: String): ArgbImage {
        assumeFile("parity/$name")
        return Fixtures.loadImage("ocr6t/parity/$name")
    }
}
