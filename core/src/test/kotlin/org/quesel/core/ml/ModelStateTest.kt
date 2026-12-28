package org.quesel.core.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelStateTest {
    private val pinned = mapOf("a.bin" to "aa", "b.bin" to "bb")

    @Test fun onlyFilesOfAnotherVersionMakeAModelOutdated() {
        assertTrue("another checksum", ModelState.outdated(mapOf("a.bin" to "a0", "b.bin" to "bb"), pinned))
        assertTrue("a file this version no longer has", ModelState.outdated(mapOf("model.onnx" to "cc"), pinned))
        assertFalse("complete", ModelState.outdated(pinned, pinned))
        assertFalse("a download stopped halfway", ModelState.outdated(mapOf("a.bin" to "AA\n"), pinned))
        assertFalse("nothing there", ModelState.outdated(emptyMap(), pinned))
    }

    @Test fun packsOfTheOtherTextEngineAreUnusedOnceThisOneReads() {
        val installed = setOf("ocr-det", "ocr-latin", "mt-en-de")
        val ocr = setOf("ocr-det", "ocr-latin", "ocr-cjk")
        assertEquals(setOf("ocr-det", "ocr-latin"), ModelState.unused(installed, ocr, true, "runtime", setOf("mt-mul-en")))
        assertEquals(emptySet<String>(), ModelState.unused(installed, ocr, false, "runtime", setOf("mt-mul-en")))
    }

    @Test fun theRuntimeIsUnusedWithoutAModelThatRunsOnIt() {
        assertEquals(setOf("runtime"), ModelState.unused(setOf("runtime", "mt-en-de"), emptySet(), true, "runtime", setOf("mt-mul-en")))
        assertEquals(emptySet<String>(), ModelState.unused(setOf("runtime", "mt-mul-en"), emptySet(), true, "runtime", setOf("mt-mul-en")))
    }
}
