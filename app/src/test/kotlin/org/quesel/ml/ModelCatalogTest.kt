package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.core.ml.PackKind
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelCatalogTest {
    @Test fun assetIndexesPreserveAllPacksAndOrdering() {
        val packs = Models.packs
        assertTrue(packs.isNotEmpty())
        assertTrue(Models.recognizers.isNotEmpty())
        assertEquals(packs.filter { it.kindType == PackKind.OCR_REC }, Models.recognizers)
        for (pack in packs) {
            assertSame(pack, Models.pack(pack.id))
            assertEquals(pack.files.sumOf { it.size }, pack.size)
        }
        assertTrue(Models.runtimeVersion.isNotBlank())
    }
}
