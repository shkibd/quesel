package org.quesel.core.verify.ocr

import java.io.File
import org.quesel.core.ocr.NcnnJni
import org.quesel.core.ocr.NcnnNet

/**
 * Loads the desktop PicoDet network from the vision fixtures, or null when unavailable. The
 * fixture directory holds the stock Linux libncnn.so and the JNI shim built by
 * tools/ncnn_jni_host.sh; either one missing skips the ncnn-backed tests.
 */
object VerifyNcnn {
    fun loadPicoDet(): NcnnNet? {
        val dir = File(VerifyFixtures.root, "vision")
        val param = File(dir, "picodet.param")
        val bin = File(dir, "picodet.bin")
        if (!param.isFile || !bin.isFile) return null
        val native = File(dir, "libncnn.so")
        val shim = File(dir, "libquesel_ncnn.so")
        if (!native.isFile || !shim.isFile) return null
        if (!NcnnJni.isLoaded) {
            try {
                NcnnJni.ensureLoaded(shim, native)
            } catch (e: UnsatisfiedLinkError) {
                return null
            }
        }
        NcnnNet.fp16Arith = false
        NcnnNet.fp16Storage = false
        return try {
            NcnnNet(param, bin, threads = 1)
        } catch (e: Exception) {
            null
        }
    }
}
