package org.quesel.core.verify

import org.junit.Assert.assertTrue
import org.junit.Test
import org.quesel.core.langid.Guess
import org.quesel.core.ocr.DetPost

/**
 * Reference copies in this source set used to declare the production names `DetPost` and `Guess`,
 * so the test output shadowed the real classes on the test classpath (Q2). Each production class
 * must load from the main output.
 */
class ProductionClassSourceTest {
    @Test
    fun productionClassesLoadFromTheMainOutput() {
        for (type in listOf(DetPost::class.java, Guess::class.java)) {
            val source = type.protectionDomain.codeSource.location.toString()
            assertTrue("${type.name} loads from $source, not from the main output", source.contains("/main/"))
        }
    }
}
