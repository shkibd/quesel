package org.quesel.ml

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.StringArray
import com.sun.jna.ptr.PointerByReference
import org.quesel.App
import org.quesel.R
import java.io.Closeable
import java.io.File
import java.io.IOException

/** C API of libbergamot.so (tools/bergamot/api/bergamot_c.h). */
private interface BergamotLib : Library {
    fun bt_create(config: String, threads: Int, error: PointerByReference?): Pointer?
    fun bt_translate(handle: Pointer, texts: StringArray, n: Int, out: PointerByReference): Int
    fun bt_free_strings(out: Pointer, n: Int)
    fun bt_destroy(handle: Pointer)
    fun bt_version(): String
}

/**
 * One Firefox Translations (Bergamot / Marian) model, translating on the CPU through the C API
 * of the bundled libbergamot.so, called with JNA like ncnn. Greedy decoding with the model's
 * lexical shortlist; a whole list of strings is translated as one batch.
 *
 * One worker thread: every extra worker holds its own copy of the model in RAM (~220 MB each)
 * and gains little on the short strings found on screens.
 */
class BergamotModel(dir: File) : Closeable {
    private var handle: Pointer?

    init {
        val config = File(dir, "config.yml")
        if (!config.exists()) config.writeText(configFor(dir))
        val err = PointerByReference()
        handle = lib.bt_create(config.path, 1, err)
        if (handle == null) {
            val msg = err.value?.let { p -> p.getString(0, "UTF-8").also { Native.free(Pointer.nativeValue(p)) } }
            throw IOException(msg ?: App.instance.getString(R.string.ml_could_not_load_model))
        }
    }

    @Synchronized
    fun translate(texts: List<String>): List<String> {
        if (texts.isEmpty()) return emptyList()
        val h = handle ?: throw IOException(App.instance.getString(R.string.ml_model_closed))
        val out = PointerByReference()
        if (lib.bt_translate(h, StringArray(texts.toTypedArray(), "UTF-8"), texts.size, out) != 0 || out.value == null)
            throw IOException(App.instance.getString(R.string.ml_translation_failed))
        val arr = out.value
        try {
            return texts.indices.map { i -> arr.getPointer(i.toLong() * Native.POINTER_SIZE)?.getString(0, "UTF-8")?.trim() ?: "" }
        } finally { lib.bt_free_strings(arr, texts.size) }
    }

    @Synchronized
    override fun close() { handle?.let { lib.bt_destroy(it) }; handle = null }

    companion object {
        private val lib: BergamotLib by lazy { Native.load("bergamot", BergamotLib::class.java) }

        /** Whether this phone's ABI has the engine (arm64-v8a and x86_64 builds are bundled); a missing one just means no local translation. */
        val available: Boolean by lazy { runCatching { lib.bt_version() }.isSuccess }

        /**
         * The model configuration Firefox uses (greedy, lexical shortlist, int8 matrices). Paths
         * are relative to the configuration file. Marian aborts the process on an option it does
         * not know, so this stays exactly the set measured in tools/bergamot.
         */
        private fun configFor(dir: File): String {
            val src = if (File(dir, "srcvocab.spm").exists()) "srcvocab.spm" else "vocab.spm"
            val trg = if (File(dir, "trgvocab.spm").exists()) "trgvocab.spm" else "vocab.spm"
            return """
                models:
                  - model.bin
                vocabs:
                  - $src
                  - $trg
                shortlist:
                  - lex.s2t.bin
                  - false
                beam-size: 1
                normalize: 1.0
                word-penalty: 0
                max-length-break: 128
                mini-batch-words: 1024
                workspace: 128
                max-length-factor: 2.0
                gemm-precision: int8shiftAlphaAll
            """.trimIndent() + "\n"
        }
    }
}
