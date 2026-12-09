package org.quesel.core.verify.ocr

import java.io.File
import org.quesel.core.ocr.Ncnn
import org.quesel.core.ocr.NcnnNet

/** Loads the desktop PicoDet network from the vision fixtures, or null when unavailable. */
object VerifyNcnn {
    fun loadPicoDet(): NcnnNet? {
        val dir = File(VerifyFixtures.root, "vision")
        val param = File(dir, "picodet.param")
        val bin = File(dir, "picodet.bin")
        if (!param.isFile || !bin.isFile) return null
        val native = File(dir, "libncnn.so")
        if (native.isFile) System.setProperty("jna.library.path", dir.absolutePath)
        if (runCatching { Ncnn.lib }.isFailure) return null
        NcnnNet.fp16Arith = false
        NcnnNet.fp16Storage = false
        return runCatching { NcnnNet(param, bin, threads = 1) }.getOrNull()
    }
}
