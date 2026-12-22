package org.quesel.ml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.BuildConfig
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

    @Test fun everyDownloadHasAnAddressThisBuildCanUse() {
        for (pack in Models.packs) {
            assertTrue(pack.id, pack.downloadable)
            for (f in pack.files) assertTrue(f.url, f.url.startsWith("https://"))
        }
        assertTrue(Outlines.missing().isNotEmpty())
    }

    @Test fun ownModelHostIsPinnedToOneRevision() {
        // A branch name would let a later upload break every installed build's downloads.
        assertTrue(BuildConfig.MODEL_BASE_URL, Regex("https://.+/resolve/[0-9a-f]{40}/").matches(BuildConfig.MODEL_BASE_URL))
    }
}
