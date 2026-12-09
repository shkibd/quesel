package org.quesel.core.vision

import org.quesel.core.ocr.ArgbImage
import org.quesel.core.geom.Box

/**
 * Decides what a tap selects, in order: an image the accessibility tree reported (refined to the
 * object inside it by the detector when the image is large enough to contain several objects),
 * the detector's smallest box containing the finger, a rectangle found from straight edges, or
 * nothing (the caller keeps its fixed square).
 */
class ObjectSelector(private val detector: BoxDetector?) {

    fun select(img: ArgbImage, tapX: Float, tapY: Float, imageRegion: Box? = null): Box? {
        if (imageRegion != null) {
            val region = imageRegion.clamp(img.width, img.height)
            if (region.area >= img.width * img.height * 0.06f) {
                val d = detector?.detect(img, tapX, tapY)
                if (d != null && region.contains(d.box.centerX, d.box.centerY) && d.box.area < region.area * 0.92f)
                    return d.box
            }
            return region
        }
        detector?.detect(img, tapX, tapY)?.let { return it.box }
        return RegionFinder.find(img, tapX, tapY)
    }
}
