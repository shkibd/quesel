package org.quesel.ml

import org.quesel.core.vision.EdgeTamNet
import org.quesel.core.vision.OutlineNet

/**
 * The downloaded outline networks (EdgeTAM). They are run by
 * [org.quesel.core.vision.ScreenOutlines]; this object only knows whether they are there and
 * supplies them.
 */
object Outlines {
    const val PACK = "edgetam"

    val ready: Boolean get() = Models.installed(PACK)

    /** The packs to offer: none when installed, or when this build knows no place to get them. */
    fun missing(): List<String> = if (ready || Models.pack(PACK)?.downloadable != true) emptyList() else listOf(PACK)

    /** Only inside [Runtime.use]. The encoder stays in fp32: in fp16 its edges drift. */
    fun net(): OutlineNet {
        val threads = Runtime.threads()
        fun load(part: String, fp16: Boolean) = Runtime.ncnn(Models.file(PACK, "$part.param"), Models.file(PACK, "$part.bin"),
            threads, recognizer = false, fp16 = fp16)
        return EdgeTamNet(encoder = load("encoder", fp16 = false), decoder = load("decoder", fp16 = true))
    }
}
