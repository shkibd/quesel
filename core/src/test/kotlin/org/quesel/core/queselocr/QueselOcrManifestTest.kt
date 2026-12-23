package org.quesel.core.queselocr

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class QueselOcrManifestTest {
    private val goodSha = "a".repeat(64)

    @Test
    fun parsesFixtureManifestAndItsPathsResolve() {
        val manifest = QueselOcrFixtures.assumeFile("MANIFEST.tsv")
        val entries = QueselOcrManifest.parse(manifest.readText())
        assertTrue("fixture manifest must list its files", entries.size > 0)
        val profile = entries.firstOrNull { it.path == "profiles/best.txt" }
        assertNotNull(profile)
        val root = manifest.parentFile ?: throw IllegalStateException("fixture manifest has no parent dir")
        val f = QueselOcrManifest.resolve(root, "profiles/best.txt")
        assertNotNull(f)
        assertTrue(f?.isFile == true)
        assertTrue(entries.any { it.path.startsWith("models/v6_tiny_det_fg/") })
    }

    @Test
    fun parsesSyntheticManifestAndRejectsBadEntries() {
        val text = "12\t$goodSha\tmodels/a/file.bin\n\n5\t${goodSha.uppercase()}\tprofiles/best.txt\n"
        val entries = QueselOcrManifest.parse(text)
        assertEquals(2, entries.size)
        assertEquals(12, entries[0].size)
        assertEquals(goodSha, entries[0].sha256)
        assertEquals("profiles/best.txt", entries[1].path)

        assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.parse("12\t$goodSha") }
        assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.parse("-1\t$goodSha\tmodels/a") }
        assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.parse("1\txyz\tmodels/a") }
        assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.parse("1\t$goodSha\t../outside") }
        assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.parse("1\t$goodSha\tmodels/../outside") }
        assertThrows(IllegalArgumentException::class.java) {
            QueselOcrManifest.parse("1\t$goodSha\tmodels/a\n2\t$goodSha\tmodels/a")
        }
    }

    @Test
    fun resolveRejectsUnsafePathsAndEscapes() {
        val root = Files.createTempDirectory("quesel-manifest-root").toFile()
        try {
            assertNotNull(QueselOcrManifest.resolve(root, "models/a/b.bin"))
            assertNull(QueselOcrManifest.resolve(root, "/etc/passwd"))
            assertNull(QueselOcrManifest.resolve(root, "models/../../etc/passwd"))
            assertNull(QueselOcrManifest.resolve(root, "models\\a"))
            assertNull(QueselOcrManifest.resolve(root, "models//a"))
            assertFalse(QueselOcrManifest.safePath(""))
            assertFalse(QueselOcrManifest.safePath("./a"))
            assertTrue(QueselOcrManifest.safePath("models/a/b.bin"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun verifyChecksPresenceSizeAndHash() {
        val dir = Files.createTempDirectory("quesel-manifest-verify").toFile()
        try {
            val file = File(dir, "model.bin")
            val entry = QueselOcrManifestEntry(5, goodSha, "models/x/model.bin")
            assertEquals(QueselOcrFileCheck.MISSING, QueselOcrManifest.verify(entry, file) { goodSha })

            file.writeText("hello")
            assertEquals(QueselOcrFileCheck.OK, QueselOcrManifest.verify(entry, file) { goodSha })
            assertEquals(QueselOcrFileCheck.SHA, QueselOcrManifest.verify(entry, file) { "b".repeat(64) })
            val wrongSize = QueselOcrManifestEntry(3, goodSha, "models/x/model.bin")
            assertEquals(QueselOcrFileCheck.SIZE, QueselOcrManifest.verify(wrongSize, file) { goodSha })
            assertEquals(
                QueselOcrFileCheck.UNREADABLE,
                QueselOcrManifest.verify(entry, file) { throw IllegalStateException("unreadable") },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun missingListsRequiredDirsAndProfileButIgnoresOptionalReaders() {
        val root = Files.createTempDirectory("quesel-manifest-missing").toFile()
        try {
            val entries = listOf(
                entry("models/v6_tiny_det_fg/det.bin"),
                entry("models/v6_tiny_rec_fg/rec.bin"),
                entry("models/script_cls_v5/cls.bin"),
                entry("models/script_cls_v6/cls.bin"),
                entry("models/v6_small_rec_fg/optional.bin"),
                entry("profiles/best.txt"),
            )
            val present = setOf(
                "models/v6_tiny_det_fg/det.bin",
                "models/v6_tiny_rec_fg/rec.bin",
                "models/script_cls_v5/cls.bin",
                "profiles/best.txt",
            )
            val current: (File, String) -> Boolean = { f, sha ->
                val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
                rel in present && sha == goodSha
            }
            val missing = QueselOcrManifest.missing(
                root, entries, "profiles/best.txt", QueselOcrBridge.REQUIRED_MODEL_DIRS, current,
            )
            assertEquals(listOf("script_cls_v6"), missing)

            // A predicate that rejects the files keeps their directories in the missing list.
            val noneCurrent = QueselOcrManifest.missing(
                root, entries, "profiles/best.txt", QueselOcrBridge.REQUIRED_MODEL_DIRS,
            ) { _, _ -> false }
            assertTrue("script_cls_v5" in noneCurrent)
            assertTrue("v6_tiny_det_fg" in noneCurrent)
            assertTrue("profiles/best.txt" in noneCurrent)
            // Only the script_cls_v5 file counts as installed: script_cls_v6 and both required
            // detector/reader dirs remain missing while the optional reader is ignored.
            val partial = QueselOcrManifest.missing(
                root, entries, "profiles/best.txt", QueselOcrBridge.REQUIRED_MODEL_DIRS,
            ) { f, _ -> f.name == "cls.bin" && f.parentFile?.name == "script_cls_v5" }
            assertEquals(listOf("v6_tiny_det_fg", "v6_tiny_rec_fg", "script_cls_v6", "profiles/best.txt"), partial)

            // A missing profile entry is reported by its relative path.
            val noProfile = QueselOcrManifest.missing(
                root, entries.filter { !it.path.startsWith("profiles/") }, "profiles/best.txt",
                QueselOcrBridge.REQUIRED_MODEL_DIRS,
            ) { f, sha -> f.relativeTo(root).path.replace(File.separatorChar, '/') in present && sha == goodSha }
            assertEquals(listOf("script_cls_v6", "profiles/best.txt"), noProfile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingRequiredModelsWhenNoRequiredEntryExists() {
        val root = Files.createTempDirectory("quesel-manifest-empty").toFile()
        try {
            val entries = listOf(entry("models/optional/x.bin"))
            val missing = QueselOcrManifest.missing(
                root, entries, "profiles/fast.txt", QueselOcrBridge.REQUIRED_MODEL_DIRS,
            ) { _, _ -> true }
            assertEquals(QueselOcrBridge.REQUIRED_MODEL_DIRS + "profiles/fast.txt", missing)
            assumeTrue("sanity: required list is not empty", QueselOcrBridge.REQUIRED_MODEL_DIRS.isNotEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadUrlAndStalePathsFollowTheManifest() {
        val base = "https://models.example/resolve/abc/"
        assertEquals("https://models.example/resolve/abc/models/v6/det.bin",
            QueselOcrManifest.downloadUrl(base, "models/v6/det.bin"))
        assertEquals("https://models.example/resolve/abc/profiles/best.txt",
            QueselOcrManifest.downloadUrl(base.trimEnd('/'), "profiles/best.txt"))
        for (bad in listOf("", "/etc/passwd", "../outside", "models/../outside", "models//a", "models\\a")) {
            assertThrows(IllegalArgumentException::class.java) { QueselOcrManifest.downloadUrl(base, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            QueselOcrManifest.downloadUrl("", "profiles/best.txt")
        }

        val listed = listOf(entry("models/a/det.bin"), entry("profiles/best.txt"))
        val existing = listOf(
            "MANIFEST.tsv", "MANIFEST.tsv.part", "MANIFEST.tsv.sha256",
            "models/a/det.bin", "models/a/det.bin.sha256", "models/a/det.bin.part",
            "profiles/best.txt", "profiles/best.txt.sha256",
            "models/old.bin", "models/old.bin.sha256", "profiles/old.txt", "models/old.bin.part",
        )
        assertEquals(listOf("models/old.bin", "models/old.bin.sha256", "profiles/old.txt", "models/old.bin.part"),
            QueselOcrManifest.stalePaths(existing, listed))
    }

    private fun entry(path: String) = QueselOcrManifestEntry(1, goodSha, path)
}
