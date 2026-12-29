package org.quesel.ml

import java.io.Closeable
import java.io.File
import java.io.IOException
import org.quesel.App
import org.quesel.R
import org.quesel.atNormalPriority
import java.util.concurrent.CancellationException

/**
 * One Firefox Translations (Bergamot / Marian) model, translating on the CPU through
 * libbergamot.so, called through Quesel's JNI shim. Greedy decoding with the model's lexical
 * shortlist. The engine sorts the strings of a call into batches of similar length for its worker
 * threads, which share one copy of the weights.
 */
class BergamotModel(dir: File) : Closeable {
    private var handle: Long

    init {
        val config = File(dir, "config.yml")
        val expected = configFor(dir)
        // An older configFor must not keep its options after the app updates.
        if (!config.exists() || config.readText() != expected) config.storeDurably(expected.toByteArray())
        if (!BergamotJni.load()) throw IOException(App.instance.getString(R.string.ml_could_not_load_model))
        // The workers keep the priority of the thread that starts them, which is often a background one.
        handle = atNormalPriority { BergamotJni.create(config.path, Runtime.threads()) }
        if (handle == 0L) throw IOException(App.instance.getString(R.string.ml_could_not_load_model))
    }
    /** [each] gets every translation as soon as it is finished, in any order; [cancelled] stops a superseded job between chunks. */
    @Synchronized
    fun translate(texts: List<String>, cancelled: () -> Boolean = { false }, each: (Int, String) -> Unit) {
        val h = handle
        if (h == 0L) throw IOException(App.instance.getString(R.string.ml_model_closed))
        for (start in texts.indices step CHUNK) {
            if (cancelled()) throw CancellationException("translation cancelled")
            val chunk = texts.subList(start, minOf(texts.size, start + CHUNK))
            var told = 0
            try {
                BergamotJni.translate(h, chunk.toTypedArray()) { i, t -> told++; each(start + i, t.trim()); !cancelled() }
            } catch (e: IOException) {
                // The engine's reason is English and technical and may quote the input (screen
                // text), so it is neither shown nor logged; it stays as the cause.
                throw IOException(App.instance.getString(R.string.ml_translation_failed), e)
            }
            if (cancelled()) throw CancellationException("translation cancelled") // also what stops the delivery early
            if (told != chunk.size) throw IOException(App.instance.getString(R.string.ml_translation_failed))
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) BergamotJni.destroy(handle)
        handle = 0
    }

    companion object {
        /** Enough work for all workers at once; what is under way cannot be stopped. */
        private const val CHUNK = 24
        /** Whether this phone's ABI has the engine (see [BergamotJni.isAvailable]). */
        val available: Boolean
            get() = BergamotJni.isAvailable(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())

        /**
         * The model configuration Firefox uses (greedy, lexical shortlist, int8 matrices). Paths
         * are relative to the configuration file. Marian aborts the process on an option it does
         * not know, so this stays exactly the set measured in tools/bergamot. mini-batch-words is
         * small, so that a screen makes a batch for each worker; less than max-length-break times
         * max-length-factor stops the engine.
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
                mini-batch-words: 256
                workspace: 128
                max-length-factor: 2.0
                gemm-precision: int8shiftAlphaAll
            """.trimIndent() + "\n"
        }
    }
}
