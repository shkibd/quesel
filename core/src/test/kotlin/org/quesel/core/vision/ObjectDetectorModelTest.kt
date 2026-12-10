package org.quesel.core.vision

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.quesel.core.geom.Box
import org.quesel.core.ocr.ArgbImage
import org.quesel.core.ocr.NcnnJni
import org.quesel.core.ocr.NcnnNet
import java.io.File
import javax.imageio.ImageIO

/**
 * Runs the real converted PicoDet network on two fixture screenshots. The fixture is fetched
 * locally (see tools/fetch_vision_fixtures.sh) and is skipped when it is not present, like the
 * OCR model tests.
 */
class ObjectDetectorModelTest {
    @Test
    fun findsTheObjectUnderTheTap() {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "vision")
        val manifest = File(dir, "manifest.txt")
        Assume.assumeTrue("vision fixtures not fetched", manifest.exists() &&
            File(dir, "picodet.param").exists() && File(dir, "picodet.bin").exists())
        val native = File(dir, "libncnn.so")
        val shim = File(dir, "libquesel_ncnn.so")
        Assume.assumeTrue("ncnn desktop library not available", native.isFile && shim.isFile)
        try {
            if (!NcnnJni.isLoaded) NcnnJni.ensureLoaded(shim, native)
        } catch (e: UnsatisfiedLinkError) {
            Assume.assumeNoException("ncnn JNI shim could not load", e)
            return
        }
        NcnnNet.fp16Arith = false
        NcnnNet.fp16Storage = false
        val net = runCatching {
            NcnnNet(File(dir, "picodet.param"), File(dir, "picodet.bin"), threads = 1)
        }.getOrElse { Assume.assumeNoException("ncnn could not load the model", it); return }
        try {
            val detector = ObjectDetector(net)
            for (line in manifest.readLines().filter { it.isNotBlank() }) {
                val p = line.split('|')
                val image = ImageIO.read(File(dir, p[0]))
                val pixels = IntArray(image.width * image.height)
                image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
                val det = detector.detect(ArgbImage(image.width, image.height, pixels), p[1].toFloat(), p[2].toFloat())
                assertNotNull("no object found in ${p[0]}", det)
                val truth = Box(p[3].toFloat(), p[4].toFloat(), p[5].toFloat(), p[6].toFloat())
                val iou = checkNotNull(det).box.iou(truth)
                println("${p[0]}: box ${det.box} truth $truth IoU $iou")
                assertTrue("IoU $iou for ${p[0]}", iou > 0.6f)
            }
        } finally { net.close() }
    }
}
