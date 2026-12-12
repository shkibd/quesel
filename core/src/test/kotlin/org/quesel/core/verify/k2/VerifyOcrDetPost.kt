package org.quesel.core.verify.k2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.DetPost
import org.quesel.core.ocr.OcrNet
import org.quesel.core.ocr.PaddleDetector
import java.util.Random

/**
 * [PaddleDetector.detect] at 421d694 against the rewritten one, on hand-picked probability maps
 * and seeded random maps. The fake [OcrNet] returns the exact map under test, so the comparison
 * isolates the post-processing (BFS, geometry, unclip, ordering).
 */
class VerifyDetPostDifferentialTest {
    private class FakeNet : OcrNet {
        var map: FloatArray = FloatArray(0)
        var width: Int = 0
        var height: Int = 0

        override fun run(input: FloatArray, shape: IntArray): Pair<FloatArray, IntArray> =
            map to intArrayOf(1, height, width)
    }

    private fun imageFor(width: Int, height: Int): ArgbImage {
        val pixels = IntArray(width * height) { i ->
            (0xff shl 24) or (((i * 31) and 0xff) shl 16) or (((i * 17) and 0xff) shl 8) or (i and 0xff)
        }
        return ArgbImage(width, height, pixels)
    }

    private fun compareDetect(
        oldDetector: V2OldPaddleDetector,
        newDetector: PaddleDetector,
        oldNet: FakeNet,
        newNet: FakeNet,
        map: FloatArray,
        width: Int,
        height: Int,
        imageWidth: Int = width,
        imageHeight: Int = height,
        maxSide: Int = 960,
        label: String,
    ): Int {
        oldNet.map = map
        oldNet.width = width
        oldNet.height = height
        newNet.map = map
        newNet.width = width
        newNet.height = height
        val image = imageFor(imageWidth, imageHeight)
        val before = V2Support.outcome { oldDetector.detect(image, maxSide) }
        val after = V2Support.outcome { newDetector.detect(image, maxSide) }
        V2Support.assertSameOutcome(before, after, label)
        if (before is V2Support.Outcome.Value && after is V2Support.Outcome.Value) {
            @Suppress("UNCHECKED_CAST")
            val oldBoxes = before.value as List<org.quesel.core.geom.Quad>
            @Suppress("UNCHECKED_CAST")
            val newBoxes = after.value as List<org.quesel.core.geom.Quad>
            V2Support.assertQuadListBits(oldBoxes, newBoxes, "$label (${width}x$height)")
            return newBoxes.size
        }
        return 0
    }

    private fun single(
        map: FloatArray,
        width: Int,
        height: Int,
        oldPost: V2OldDetPost = V2OldDetPost.V5,
        newPost: DetPost = DetPost.V5,
        imageWidth: Int = width,
        imageHeight: Int = height,
        maxSide: Int = 960,
        label: String = "map ${width}x$height",
    ) {
        val oldNet = FakeNet()
        val newNet = FakeNet()
        compareDetect(
            V2OldPaddleDetector(oldNet, oldPost), PaddleDetector(newNet, newPost),
            oldNet, newNet, map, width, height, imageWidth, imageHeight, maxSide, label,
        )
    }

    private fun constant(width: Int, height: Int, value: Float): FloatArray = FloatArray(width * height) { value }

    @Test
    fun shapeAndValueCornerCases() {
        single(FloatArray(1), 1, 1, label = "1x1 zero")
        single(FloatArray(1) { 1f }, 1, 1, label = "1x1 one")
        single(FloatArray(1) { 0.35f }, 1, 1, label = "1x1 at threshold")
        single(FloatArray(1) { Float.NaN }, 1, 1, label = "1x1 NaN")
        single(constant(1, 100, 1f), 1, 100, label = "1x100 all one")
        single(constant(100, 1, 1f), 100, 1, label = "100x1 all one")
        single(constant(2, 300, 0.9f), 2, 300, label = "2x300 strip")
        single(constant(300, 2, 0.9f), 300, 2, label = "300x2 strip")
        single(constant(32, 32, 0f), 32, 32, label = "all zero")
        single(constant(32, 32, 1f), 32, 32, label = "all one")
        single(constant(64, 48, 0.35f), 64, 48, label = "all exactly threshold")
        single(constant(64, 48, 0.351f), 64, 48, label = "all just above threshold")
        val checker = FloatArray(63 * 65) { i ->
            val x = i % 63
            val y = i / 63
            if ((x + y) % 2 == 0) 0.9f else 0f
        }
        single(checker, 63, 65, label = "checkerboard 1px")
        val blocks = FloatArray(64 * 64) { i ->
            val x = i % 64
            val y = i / 64
            if ((x / 2 + y / 2) % 2 == 0) 0.9f else 0f
        }
        single(blocks, 64, 64, label = "checkerboard 2px")
        val sparse = FloatArray(96 * 96)
        val random = Random(2026121206L)
        repeat(500) {
            val x = random.nextInt(90)
            val y = random.nextInt(90)
            for (dy in 0 until 4) for (dx in 0 until 4) sparse[(y + dy) * 96 + x + dx] = 0.9f
        }
        single(sparse, 96, 96, label = "many tiny blobs")
        val nanPockets = FloatArray(40 * 40) { i ->
            when {
                i % 13 == 0 -> Float.NaN
                i % 7 == 0 -> 0.9f
                i % 3 == 0 -> 0.2f
                else -> 0f
            }
        }
        single(nanPockets, 40, 40, label = "NaN pockets")
        single(constant(960, 960, 0.9f), 960, 960, label = "960x960 one huge blob")
        single(constant(960, 960, 0f), 960, 960, label = "960x960 zero")
        val strip = FloatArray(960)
        for (x in 0 until 960) strip[x] = if (x % 50 < 30) 0.9f else 0f
        single(strip, 960, 1, label = "960x1 strip")
        single(strip, 1, 960, label = "1x960 strip")
        val grid = FloatArray(120 * 80)
        for (y0 in intArrayOf(10, 40)) {
            for (x0 in intArrayOf(10, 30, 50, 70, 90)) {
                for (y in y0 until y0 + 6) for (x in x0 until x0 + 6) grid[y * 120 + x] = 0.9f
            }
        }
        single(grid, 120, 80, label = "grid with tied bands")
    }

    @Test
    fun componentThresholdsAndSizes() {
        for (value in listOf(0.1f, 0.3f, 0.5f, 0.6f, 0.7f, 0.9f)) {
            val post = V2OldDetPost(0.05f, value.toDouble(), 1.5) to DetPost(0.05f, value.toDouble(), 1.5)
            single(constant(40, 40, value), 40, 40, post.first, post.second,
                label = "constant mean exactly $value")
        }
        val mixed = FloatArray(40 * 40) { i -> if ((i % 40) < 20) 0.2f else 0.8f }
        single(mixed, 40, 40, V2OldDetPost(0.05f, 0.5, 1.5), DetPost(0.05f, 0.5, 1.5),
            label = "mixed mean exactly 0.5")
        val vertical = FloatArray(40 * 40) { i -> if ((i / 40) < 20) 0.2f else 0.8f }
        single(vertical, 40, 40, V2OldDetPost(0.05f, 0.5, 1.5), DetPost(0.05f, 0.5, 1.5),
            label = "vertical mixed mean exactly 0.5")
        for (side in 3..6) {
            val map = FloatArray(20 * 20)
            for (y in 5 until 5 + side) for (x in 5 until 5 + side) map[y * 20 + x] = 0.9f
            single(map, 20, 20, V2OldDetPost(0.05f, 0.0, 0.0), DetPost(0.05f, 0.0, 0.0),
                label = "blob ${side}x$side unclip 0")
            single(map, 20, 20, V2OldDetPost(0.05f, 0.0, 1.5), DetPost(0.05f, 0.0, 1.5),
                label = "blob ${side}x$side unclip 1.5")
        }
    }

    @Test
    fun wideProbabilityMapMatchesOld() {
        val width = 70_000
        val height = 10
        val map = FloatArray(width * height)
        for (y in 2..5) for (x in 65_500..65_511) map[y * width + x] = 0.9f
        single(map, width, height, imageWidth = 200, imageHeight = 200, label = "70000x10 block past 16 bits")
    }

    @Test
    fun postParameterVariants() {
        val random = Random(2026121207L)
        val map = FloatArray(48 * 40) { if (random.nextInt(10) < 3) 0.8f else 0.05f }
        val posts = listOf(
            V2OldDetPost(0f, 0.0, 0.0) to DetPost(0f, 0.0, 0.0),
            V2OldDetPost(0.5f, 0.5, 1.0) to DetPost(0.5f, 0.5, 1.0),
            V2OldDetPost(1f, 1.0, 2.0) to DetPost(1f, 1.0, 2.0),
            V2OldDetPost(-1f, 0.0, 1.5) to DetPost(-1f, 0.0, 1.5),
            V2OldDetPost.V6 to DetPost.V6,
        )
        for ((oldPost, newPost) in posts) single(map, 48, 40, oldPost, newPost, label = "post $oldPost")
    }

    @Test
    fun scalingAndMaxSide() {
        val random = Random(2026121208L)
        val map = FloatArray(20 * 10) { if (random.nextInt(3) == 0) 0.9f else 0f }
        for (imageSize in listOf(20 to 10, 40 to 20, 100 to 50, 200 to 100)) {
            single(map, 20, 10, imageWidth = imageSize.first, imageHeight = imageSize.second,
                label = "scaled ${imageSize.first}x${imageSize.second}")
        }
        for (maxSide in listOf(1, 16, 32, 100, 960)) {
            single(map, 20, 10, maxSide = maxSide, imageWidth = 100, imageHeight = 50,
                label = "maxSide=$maxSide")
        }
        for (maxSide in listOf(0, -1)) {
            val oldNet = FakeNet()
            val newNet = FakeNet()
            oldNet.map = map; oldNet.width = 20; oldNet.height = 10
            newNet.map = map; newNet.width = 20; newNet.height = 10
            val before = V2Support.outcome {
                V2OldPaddleDetector(oldNet, V2OldDetPost.V5).detect(imageFor(100, 50), maxSide)
            }
            val after = V2Support.outcome {
                PaddleDetector(newNet, DetPost.V5).detect(imageFor(100, 50), maxSide)
            }
            V2Support.assertSameOutcome(before, after, "maxSide=$maxSide")
        }
    }

    private fun randomMap(random: Random, width: Int, height: Int, style: Int): FloatArray {
        val map = FloatArray(width * height)
        when (style) {
            0 -> for (i in map.indices) map[i] = random.nextFloat()
            1 -> {
                val count = 1 + random.nextInt((width * height / 8).coerceAtLeast(1))
                repeat(count) { map[random.nextInt(map.size)] = 0.7f + random.nextFloat() * 0.3f }
            }
            2 -> {
                val blobs = 1 + random.nextInt(8)
                repeat(blobs) {
                    val bw = 1 + random.nextInt(6)
                    val bh = 1 + random.nextInt(6)
                    val x0 = random.nextInt(width)
                    val y0 = random.nextInt(height)
                    val value = 0.4f + random.nextFloat() * 0.6f
                    for (y in y0 until (y0 + bh).coerceAtMost(height)) {
                        for (x in x0 until (x0 + bw).coerceAtMost(width)) map[y * width + x] = value
                    }
                }
            }
            3 -> for (y in 0 until height) for (x in 0 until width) {
                map[y * width + x] = if ((x + y) % 2 == 0) 0.9f else 0.1f
            }
            4 -> {
                val value = when (random.nextInt(6)) {
                    0 -> 0f
                    1 -> 1f
                    2 -> 0.35f
                    3 -> Float.NaN
                    4 -> -1f
                    else -> 2f
                }
                java.util.Arrays.fill(map, value)
            }
            else -> for (i in map.indices) {
                map[i] = when (random.nextInt(8)) {
                    0 -> 0f
                    1 -> 0.349999f
                    2 -> 0.35f
                    3 -> 0.350001f
                    4 -> 1f
                    5 -> Float.NaN
                    else -> random.nextFloat()
                }
            }
        }
        return map
    }

    @Test
    fun seededRandomMapsMatchOld() {
        val random = Random(2026121209L)
        val oldV5 = V2OldPaddleDetector(FakeNet(), V2OldDetPost.V5)
        val newV5 = PaddleDetector(FakeNet(), DetPost.V5)
        val oldNet = oldV5.net as FakeNet
        val newNet = newV5.net as FakeNet
        var boxes = 0
        repeat(10_000) { index ->
            val sizeClass = index % 10
            val width = when {
                sizeClass < 6 -> 1 + random.nextInt(16)
                sizeClass < 9 -> 1 + random.nextInt(32)
                else -> 1 + random.nextInt(64)
            }
            val height = when {
                sizeClass < 6 -> 1 + random.nextInt(16)
                sizeClass < 9 -> 1 + random.nextInt(32)
                else -> 1 + random.nextInt(64)
            }
            val map = randomMap(random, width, height, random.nextInt(6))
            boxes += compareDetect(oldV5, newV5, oldNet, newNet, map, width, height,
                label = "random map #$index ${width}x$height")
        }
        assertTrue("the random maps produced only $boxes boxes; the comparison would be vacuous", boxes > 1000)
    }

    @Test
    fun detectorReuseAcrossMapsMatchesOld() {
        val random = Random(2026121210L)
        val oldNet = FakeNet()
        val newNet = FakeNet()
        val oldDetector = V2OldPaddleDetector(oldNet, V2OldDetPost.V5)
        val newDetector = PaddleDetector(newNet, DetPost.V5)
        var boxes = 0
        repeat(300) { index ->
            val width = 1 + random.nextInt(40)
            val height = 1 + random.nextInt(40)
            val map = randomMap(random, width, height, random.nextInt(6))
            boxes += compareDetect(oldDetector, newDetector, oldNet, newNet, map, width, height,
                label = "reuse #$index ${width}x$height")
        }
        assertTrue("buffer reuse produced only $boxes boxes", boxes > 100)
    }

    @Test
    fun realDetectorOnFixtureImagesMatchesOld() {
        V2Support.assumeFixtures("ocr/det.onnx")
        val dir = V2Support.fixture("ocr/images")
        assumeTrue("OCR image fixtures are missing", dir.isDirectory)
        val files = (dir.listFiles { file -> file.extension == "png" } ?: emptyArray()).sortedBy { it.name }
        assumeTrue("OCR image fixtures are missing", files.isNotEmpty())
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        val options = ai.onnxruntime.OrtSession.SessionOptions()
        val session = try {
            env.createSession(V2Support.fixture("ocr/det.onnx").absolutePath, options)
        } finally {
            options.close()
        }
        try {
            val oldDetector = V2OldPaddleDetector(org.quesel.core.ocr.OrtNet(session), V2OldDetPost.V5)
            val newDetector = PaddleDetector(org.quesel.core.ocr.OrtNet(session), DetPost.V5)
            for (file in files) {
                val image = V2Support.loadImage("ocr/images/${file.name}")
                for (maxSide in listOf(960, 320)) {
                    val before = oldDetector.detect(image, maxSide)
                    val after = newDetector.detect(image, maxSide)
                    V2Support.assertQuadListBits(before, after, "${file.name} maxSide=$maxSide")
                }
            }
        } finally {
            session.close()
        }
    }

    @Test
    fun detectReturnsExpectedCountForOneBlob() {
        val map = FloatArray(40 * 40)
        for (y in 10 until 30) for (x in 5 until 35) map[y * 40 + x] = 0.9f
        val net = FakeNet()
        val detector = PaddleDetector(net, DetPost.V5)
        net.map = map; net.width = 40; net.height = 40
        val boxes = detector.detect(imageFor(40, 40))
        assertEquals(1, boxes.size)
        assertTrue(boxes[0].bounds()[2] > boxes[0].bounds()[0])
        assertTrue(boxes[0].bounds()[3] > boxes[0].bounds()[1])
    }
}
