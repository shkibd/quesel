package org.quesel.ml

import java.io.Closeable
import java.io.File
import java.io.IOException
import org.quesel.App
import org.quesel.R
import java.util.concurrent.CancellationException

/**
 * One Firefox Translations (Bergamot / Marian) model, translating on the CPU through
 * libbergamot.so, called through Quesel's JNI shim. Greedy decoding with the model's lexical
 * shortlist; a whole list of strings is translated as one batch.
 *
 * One worker thread: every extra worker holds its own copy of the model in RAM (~220 MB each)
 * and gains little on the short strings found on screens.
 */
class BergamotModel(dir: File) : Closeable {
    private var handle: Long

    init {
        val config = File(dir, "config.yml")
        val expected = configFor(dir)
        // An older configFor must not keep its options after the app updates.
        if (!config.exists() || config.readText() != expected) config.storeDurably(expected.toByteArray())
        if (!BergamotJni.load()) throw IOException(App.instance.getString(R.string.ml_could_not_load_model))
        handle = BergamotJni.create(config.path, 1)
        if (handle == 0L) throw IOException(App.instance.getString(R.string.ml_could_not_load_model))
    }
    /** Translates in chunks of eight, so [cancelled] stops a superseded job between them. */
    @Synchronized
    fun translate(texts: List<String>, cancelled: () -> Boolean = { false }): List<String> {
        if (texts.isEmpty()) return emptyList()
        val h = handle
        if (h == 0L) throw IOException(App.instance.getString(R.string.ml_model_closed))
        return texts.chunked(CHUNK).flatMap { chunk ->
            if (cancelled()) throw CancellationException("translation cancelled")
            val translated = try {
                BergamotJni.translate(h, chunk.toTypedArray())
            } catch (e: IOException) {
                // The engine's reason is English and technical and may quote the input (screen
                // text), so it is neither shown nor logged; it stays as the cause.
                throw IOException(App.instance.getString(R.string.ml_translation_failed), e)
            }
            if (translated.size != chunk.size) throw IOException(App.instance.getString(R.string.ml_translation_failed))
            translated.map { it.trim() }
        }
    }

    @Synchronized
    override fun close() {
        if (handle != 0L) BergamotJni.destroy(handle)
        handle = 0
    }

    companion object {
        private const val CHUNK = 8
        /** Whether this phone's ABI has the engine (see [BergamotJni.isAvailable]). */
        val available: Boolean
            get() = BergamotJni.isAvailable(android.os.Looper.myLooper() == android.os.Looper.getMainLooper())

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
