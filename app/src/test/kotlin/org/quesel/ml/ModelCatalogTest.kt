package org.quesel.ml

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.quesel.BuildConfig
import org.quesel.Sha256
import org.quesel.core.ml.PackKind
import org.quesel.core.ocr6t.Ocr6tManifest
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
        assertTrue(BuildConfig.OCR6T_BASE_URL, Regex("https://.+/resolve/[0-9a-f]{40}/").matches(BuildConfig.OCR6T_BASE_URL))
        assertTrue(Regex("[0-9a-f]{64}").matches(BuildConfig.OCR6T_MANIFEST_SHA256))
    }

    @Test fun downloadSizeShownMatchesThePinnedManifest() {
        assertEquals(BuildConfig.OCR6T_SET_BYTES, Ocr6tDownload.cachedSize())
        val manifest = File("../core/fixtures/ocr6t/${Ocr6tManifest.MANIFEST}")
        assumeTrue("ocr6t fixtures not fetched", manifest.isFile)
        assumeTrue("fixtures of another model set", Sha256.of(manifest) == BuildConfig.OCR6T_MANIFEST_SHA256)
        assertEquals(Ocr6tManifest.parse(manifest.readText()).sumOf { it.size }, BuildConfig.OCR6T_SET_BYTES)
    }
}
