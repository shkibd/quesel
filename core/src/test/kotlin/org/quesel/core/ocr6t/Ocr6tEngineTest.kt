package org.quesel.core.ocr6t

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.quesel.core.ocr.ArgbImage

class Ocr6tEngineTest {
    @Before
    fun setUp() {
        Ocr6tFixtures.assumeLoaded()
    }

    @Test
    fun closedEngineRejectsCalls() {
        val models = Ocr6tFixtures.assumeModels()
        val profile = Ocr6tFixtures.assumeFile("profiles/fast.txt")
        val engine = Ocr6tEngine.open(profile, models, recWorkers = 4)
        engine.close()
        engine.close() // idempotent
        assertThrows(IllegalStateException::class.java) {
            engine.run(ArgbImage(1, 1, intArrayOf(0xFF000000.toInt())))
        }
        assertThrows(IllegalStateException::class.java) { engine.reinit() }
        assertThrows(IllegalStateException::class.java) { engine.trim() }
    }

    @Test
    fun missingOptionalReaderIsReportedAndReinitPicksItUp() {
        val models = Ocr6tFixtures.assumeModels()
        val profile = Ocr6tFixtures.assumeFile("profiles/fast.txt")
        val image = Ocr6tFixtures.loadImage("jawild_0002.png")
        val temp = Files.createTempDirectory("quesel-ocr6t-models")
        try {
            copyTree(models.toPath(), temp, Path.of("v6_small_rec_fg"))
            Ocr6tEngine.open(profile, temp.toFile(), recWorkers = 4).use { engine ->
                val first = engine.run(image)
                assertTrue("engine must still read lines without the optional reader", first.lines.isNotEmpty())
                assertTrue(
                    "missingModels must name v6_small_rec_fg, got ${first.missingModels}",
                    first.missingModels.any { it.replace('\\', '/').endsWith("v6_small_rec_fg") },
                )

                copyTree(
                    models.toPath().resolve("v6_small_rec_fg"),
                    temp.resolve("v6_small_rec_fg"),
                )
                engine.reinit()
                val second = engine.run(image)
                assertTrue(
                    "after reinit the restored reader must not be missing, got ${second.missingModels}",
                    second.missingModels.none { it.replace('\\', '/').endsWith("v6_small_rec_fg") },
                )
                assertTrue(second.lines.isNotEmpty())
            }
        } finally {
            deleteTree(temp)
        }
    }

    @Test
    fun callsFromTwoThreadsAreSerialised() {
        val models = Ocr6tFixtures.assumeModels()
        val profile = Ocr6tFixtures.assumeFile("profiles/fast.txt")
        val image = Ocr6tFixtures.loadImage("cord_val_0.png")
        Ocr6tEngine.open(profile, models, recWorkers = 4).use { engine ->
            // The latch check proves that a second caller cannot enter the engine's critical
            // section while the first one is inside it.
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val secondEntered = CountDownLatch(1)
            val first = Thread({
                engine.exclusive {
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }, "ocr6t-serialised-first")
            val second = Thread({
                engine.exclusive { secondEntered.countDown() }
            }, "ocr6t-serialised-second")
            first.start()
            assertTrue("first thread did not enter", entered.await(5, TimeUnit.SECONDS))
            second.start()
            assertFalse(
                "second thread entered while the first was inside",
                secondEntered.await(300, TimeUnit.MILLISECONDS),
            )
            release.countDown()
            assertTrue("second thread did not run after release", secondEntered.await(5, TimeUnit.SECONDS))
            first.join(5000)
            second.join(5000)

            // Two real runs on one engine arrive concurrently and must both succeed and agree.
            val outA = AtomicReference<Any>()
            val outB = AtomicReference<Any>()
            val runA = Thread({
                outA.set(
                    try {
                        engine.run(image)
                    } catch (e: Exception) {
                        e
                    },
                )
            }, "ocr6t-run-a")
            val runB = Thread({
                outB.set(
                    try {
                        engine.run(image)
                    } catch (e: Exception) {
                        e
                    },
                )
            }, "ocr6t-run-b")
            runA.start()
            runB.start()
            runA.join(30_000)
            runB.join(30_000)
            val resultA = outA.get()
            val resultB = outB.get()
            assertTrue("run A failed: $resultA", resultA is Ocr6tResult)
            assertTrue("run B failed: $resultB", resultB is Ocr6tResult)
            val a = resultA as Ocr6tResult
            val b = resultB as Ocr6tResult
            assertNotNull(a.lines)
            assertEquals(a.lines.map { it.text }, b.lines.map { it.text })
        }
    }

    private fun copyTree(source: Path, target: Path, skipRelative: Path? = null) {
        Files.walk(source).use { paths ->
            for (path in paths) {
                val relative = source.relativize(path)
                if (skipRelative != null && relative.startsWith(skipRelative)) continue
                val destination = target.resolve(relative.toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(destination)
                } else {
                    val parent = destination.parent
                    if (parent != null) Files.createDirectories(parent)
                    Files.copy(path, destination, StandardCopyOption.REPLACE_EXISTING)
                }
            }
        }
    }

    private fun deleteTree(root: Path) {
        if (!Files.exists(root)) return
        Files.walk(root).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}
