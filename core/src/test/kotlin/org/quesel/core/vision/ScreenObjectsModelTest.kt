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
 * Runs the real converted PicoDet over the whole fixture screenshots: the tiled open-time pass
 * must still find the known objects. The fixture is fetched locally (see
 * tools/fetch_vision_fixtures.sh) and is skipped, file by file, when it is not present.
 */
class ScreenObjectsModelTest {
    @Test
    fun findsTheKnownObjectsOnTheWholeScreen() {
        val dir = File(System.getProperty("quesel.fixtures") ?: "core/fixtures", "vision")
        val manifest = File(dir, "manifest.txt")
        val param = File(dir, "picodet.param")
        val bin = File(dir, "picodet.bin")
        Assume.assumeTrue("vision fixtures not fetched", manifest.exists() && param.exists() && bin.exists())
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
        val net = runCatching { NcnnNet(param, bin, threads = 1) }
            .getOrElse { Assume.assumeNoException("ncnn could not load the model", it); return }
        try {
            val detector = ObjectDetector(net)
            for (line in manifest.readLines().filter { it.isNotBlank() }) {
                val p = line.split('|')
                val file = File(dir, p[0])
                Assume.assumeTrue("${p[0]} not present", file.isFile)
                val image = ImageIO.read(file)
                Assume.assumeTrue("${p[0]} could not be decoded", image != null)
                val pixels = IntArray(image.width * image.height)
                image.getRGB(0, 0, image.width, image.height, pixels, 0, image.width)
                val markers = ScreenObjects.detect(detector, ArgbImage(image.width, image.height, pixels),
                    minSide = 96f)
                val truth = Box(p[3].toFloat(), p[4].toFloat(), p[5].toFloat(), p[6].toFloat())
                println("${p[0]}: markers ${markers.map { it.box }} truth $truth")
                val found = ScreenObjects.hit(markers, truth.centerX, truth.centerY)
                assertNotNull("no marker on ${p[0]} (truth $truth)", found)
                val iou = checkNotNull(found).box.iou(truth)
                assertTrue("IoU $iou for ${p[0]}", iou > 0.4f)
            }
        } finally {
            net.close()
        }
    }
}
