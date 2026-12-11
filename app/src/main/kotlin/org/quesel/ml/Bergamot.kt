package org.quesel.ml

import java.io.Closeable
import java.io.File
import java.io.IOException
import org.quesel.App
import org.quesel.R
import java.util.concurrent.CancellationException

/** JNI entry points of libbergamot.so (tools/bergamot/api/bergamot_jni.cpp). */
internal object BergamotJni {
    @Volatile private var loaded = false

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        System.loadLibrary("bergamot")
        loaded = true
    }

    @JvmStatic external fun create(config: String, threads: Int): Long
    @JvmStatic external fun translate(handle: Long, texts: Array<String>): Array<String>
    @JvmStatic external fun destroy(handle: Long)
    @JvmStatic external fun version(): String
}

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
        if (!config.exists() || config.readText() != expected) config.writeText(expected)
        BergamotJni.ensureLoaded()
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
            val translated = BergamotJni.translate(h, chunk.toTypedArray())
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

        /** Whether this phone's ABI has the engine; a missing library just means no local translation. */
        val available: Boolean by lazy {
            // A missing ABI is an expected, harmless failure: the UI then offers cloud translation.
            try {
                BergamotJni.ensureLoaded()
                BergamotJni.version()
                true
            } catch (e: UnsatisfiedLinkError) {
                false
            }
        }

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
