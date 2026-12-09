package org.quesel.core.mt

import org.junit.Assume
import java.io.File

/** Fixture tree shared by the translation tests; a partial checkout must skip, never fail. */
internal object Fixtures {
    private val root = File(System.getProperty("quesel.fixtures") ?: "core/fixtures")

    fun dir(): File = File(root, "mt-de-en")

    /** Returns the model directory after assuming every named file exists. */
    fun require(vararg names: String): File {
        val dir = dir()
        val missing = names.filterNot { File(dir, it).isFile }
        Assume.assumeTrue("missing fixtures in $dir: ${missing.joinToString()}", missing.isEmpty())
        return dir
    }
}
