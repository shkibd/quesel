package org.quesel.ml

import org.quesel.core.vision.EdgeTamNet
import org.quesel.core.vision.OutlineNet

/**
 * The downloaded outline networks (EdgeTAM, and PP-PicoDet and TopFormer for its clues). They are run by
 * [org.quesel.core.vision.ScreenOutlines]; this object only knows whether they are there and
 * supplies them.
 */
object Outlines {
    const val PACK = "edgetam"

    val ready: Boolean get() = Models.installed(PACK)

    /** The packs to offer: none when installed, or when this build knows no place to get them. */
    fun missing(): List<String> = if (ready || Models.pack(PACK)?.downloadable != true) emptyList() else listOf(PACK)

    /** Only inside [Runtime.use]. */
    fun net(): OutlineNet {
        val threads = Runtime.threads()
        fun load(part: String, threads: Int, fp16: Boolean) = Runtime.ncnn(Models.file(PACK, "$part.param"), Models.file(PACK, "$part.bin"),
            threads, recognizer = false, fp16 = fp16)
        return EdgeTamNet(encoder = load("encoder", threads, fp16 = false), decoder = load("decoder", 1, fp16 = true),
            detector = load("detector", 1, fp16 = true), scene = load("scene", 1, fp16 = true),
            workers = OutlineNet.Workers(threads.coerceAtMost(WorkerPool.MAX)) { jobs -> WorkerPool.all(jobs, threads) })
    }
}
