package org.quesel.core.ocr6t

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

class Ocr6tManifestTest {
    private val goodSha = "a".repeat(64)

    @Test
    fun parsesFixtureManifestAndItsPathsResolve() {
        val manifest = Ocr6tFixtures.assumeFile("MANIFEST.tsv")
        val entries = Ocr6tManifest.parse(manifest.readText())
        assertTrue("fixture manifest must list its files", entries.size > 0)
        val profile = entries.firstOrNull { it.path == "profiles/best.txt" }
        assertNotNull(profile)
        val root = manifest.parentFile ?: throw IllegalStateException("fixture manifest has no parent dir")
        val f = Ocr6tManifest.resolve(root, "profiles/best.txt")
        assertNotNull(f)
        assertTrue(f?.isFile == true)
        assertTrue(entries.any { it.path.startsWith("models/v6_tiny_det_fg/") })
    }

    @Test
    fun parsesSyntheticManifestAndRejectsBadEntries() {
        val text = "12\t$goodSha\tmodels/a/file.bin\n\n5\t${goodSha.uppercase()}\tprofiles/best.txt\n"
        val entries = Ocr6tManifest.parse(text)
        assertEquals(2, entries.size)
        assertEquals(12, entries[0].size)
        assertEquals(goodSha, entries[0].sha256)
        assertEquals("profiles/best.txt", entries[1].path)

        assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.parse("12\t$goodSha") }
        assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.parse("-1\t$goodSha\tmodels/a") }
        assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.parse("1\txyz\tmodels/a") }
        assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.parse("1\t$goodSha\t../outside") }
        assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.parse("1\t$goodSha\tmodels/../outside") }
        assertThrows(IllegalArgumentException::class.java) {
            Ocr6tManifest.parse("1\t$goodSha\tmodels/a\n2\t$goodSha\tmodels/a")
        }
    }

    @Test
    fun resolveRejectsUnsafePathsAndEscapes() {
        val root = Files.createTempDirectory("quesel-manifest-root").toFile()
        try {
            assertNotNull(Ocr6tManifest.resolve(root, "models/a/b.bin"))
            assertNull(Ocr6tManifest.resolve(root, "/etc/passwd"))
            assertNull(Ocr6tManifest.resolve(root, "models/../../etc/passwd"))
            assertNull(Ocr6tManifest.resolve(root, "models\\a"))
            assertNull(Ocr6tManifest.resolve(root, "models//a"))
            assertFalse(Ocr6tManifest.safePath(""))
            assertFalse(Ocr6tManifest.safePath("./a"))
            assertTrue(Ocr6tManifest.safePath("models/a/b.bin"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun verifyChecksPresenceSizeAndHash() {
        val dir = Files.createTempDirectory("quesel-manifest-verify").toFile()
        try {
            val file = File(dir, "model.bin")
            val entry = Ocr6tManifestEntry(5, goodSha, "models/x/model.bin")
            assertEquals(Ocr6tFileCheck.MISSING, Ocr6tManifest.verify(entry, file) { goodSha })

            file.writeText("hello")
            assertEquals(Ocr6tFileCheck.OK, Ocr6tManifest.verify(entry, file) { goodSha })
            assertEquals(Ocr6tFileCheck.SHA, Ocr6tManifest.verify(entry, file) { "b".repeat(64) })
            val wrongSize = Ocr6tManifestEntry(3, goodSha, "models/x/model.bin")
            assertEquals(Ocr6tFileCheck.SIZE, Ocr6tManifest.verify(wrongSize, file) { goodSha })
            assertEquals(
                Ocr6tFileCheck.UNREADABLE,
                Ocr6tManifest.verify(entry, file) { throw IllegalStateException("unreadable") },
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
                entry("models/script_cls_v2/cls.bin"),
                entry("models/script_cls_v4/cls.bin"),
                entry("models/v6_small_rec_fg/optional.bin"),
                entry("profiles/best.txt"),
            )
            val present = setOf(
                "models/v6_tiny_det_fg/det.bin",
                "models/v6_tiny_rec_fg/rec.bin",
                "models/script_cls_v2/cls.bin",
                "profiles/best.txt",
            )
            val current: (File, String) -> Boolean = { f, sha ->
                val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
                rel in present && sha == goodSha
            }
            val missing = Ocr6tManifest.missing(
                root, entries, "profiles/best.txt", Ocr6tBridge.REQUIRED_MODEL_DIRS, current,
            )
            assertEquals(listOf("script_cls_v4"), missing)

            // A predicate that rejects the files keeps their directories in the missing list.
            val noneCurrent = Ocr6tManifest.missing(
                root, entries, "profiles/best.txt", Ocr6tBridge.REQUIRED_MODEL_DIRS,
            ) { _, _ -> false }
            assertTrue("script_cls_v2" in noneCurrent)
            assertTrue("v6_tiny_det_fg" in noneCurrent)
            assertTrue("profiles/best.txt" in noneCurrent)
            // Only the script_cls_v2 file counts as installed: script_cls_v4 and both required
            // detector/reader dirs remain missing while the optional reader is ignored.
            val partial = Ocr6tManifest.missing(
                root, entries, "profiles/best.txt", Ocr6tBridge.REQUIRED_MODEL_DIRS,
            ) { f, _ -> f.name == "cls.bin" && f.parentFile?.name == "script_cls_v2" }
            assertEquals(listOf("v6_tiny_det_fg", "v6_tiny_rec_fg", "script_cls_v4", "profiles/best.txt"), partial)

            // A missing profile entry is reported by its relative path.
            val noProfile = Ocr6tManifest.missing(
                root, entries.filter { !it.path.startsWith("profiles/") }, "profiles/best.txt",
                Ocr6tBridge.REQUIRED_MODEL_DIRS,
            ) { f, sha -> f.relativeTo(root).path.replace(File.separatorChar, '/') in present && sha == goodSha }
            assertEquals(listOf("script_cls_v4", "profiles/best.txt"), noProfile)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun missingRequiredModelsWhenNoRequiredEntryExists() {
        val root = Files.createTempDirectory("quesel-manifest-empty").toFile()
        try {
            val entries = listOf(entry("models/optional/x.bin"))
            val missing = Ocr6tManifest.missing(
                root, entries, "profiles/fast.txt", Ocr6tBridge.REQUIRED_MODEL_DIRS,
            ) { _, _ -> true }
            assertEquals(Ocr6tBridge.REQUIRED_MODEL_DIRS + "profiles/fast.txt", missing)
            assumeTrue("sanity: required list is not empty", Ocr6tBridge.REQUIRED_MODEL_DIRS.isNotEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun downloadUrlAndOrderAndStalePathsFollowTheManifest() {
        val base = "https://models.example/resolve/abc/"
        assertEquals("https://models.example/resolve/abc/models/v6/det.bin",
            Ocr6tManifest.downloadUrl(base, "models/v6/det.bin"))
        assertEquals("https://models.example/resolve/abc/profiles/best.txt",
            Ocr6tManifest.downloadUrl(base.trimEnd('/'), "profiles/best.txt"))
        for (bad in listOf("", "/etc/passwd", "../outside", "models/../outside", "models//a", "models\\a")) {
            assertThrows(IllegalArgumentException::class.java) { Ocr6tManifest.downloadUrl(base, bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            Ocr6tManifest.downloadUrl("", "profiles/best.txt")
        }

        val entries = listOf(
            entry("models/optional/reader.bin"),
            entry("models/v6_tiny_rec_fg/rec.bin"),
            entry("profiles/best.txt"),
            entry("models/script_cls_v2/cls.bin"),
            entry("profiles/fast.txt"),
            entry("models/v6_small_rec_fg/small.bin"),
        )
        val ordered = Ocr6tManifest.downloadOrder(
            entries, listOf("v6_tiny_det_fg", "v6_tiny_rec_fg", "script_cls_v2"))
        assertEquals(listOf(
            "profiles/best.txt", "profiles/fast.txt",
            "models/v6_tiny_rec_fg/rec.bin", "models/script_cls_v2/cls.bin",
            "models/optional/reader.bin", "models/v6_small_rec_fg/small.bin",
        ), ordered.map { it.path })

        val listed = listOf(entry("models/a/det.bin"), entry("profiles/best.txt"))
        val existing = listOf(
            "MANIFEST.tsv", "MANIFEST.tsv.part", "MANIFEST.tsv.sha256",
            "models/a/det.bin", "models/a/det.bin.sha256", "models/a/det.bin.part",
            "profiles/best.txt", "profiles/best.txt.sha256",
            "models/old.bin", "models/old.bin.sha256", "profiles/old.txt", "models/old.bin.part",
        )
        assertEquals(listOf("models/old.bin", "models/old.bin.sha256", "profiles/old.txt", "models/old.bin.part"),
            Ocr6tManifest.stalePaths(existing, listed))
    }

    private fun entry(path: String) = Ocr6tManifestEntry(1, goodSha, path)
}
