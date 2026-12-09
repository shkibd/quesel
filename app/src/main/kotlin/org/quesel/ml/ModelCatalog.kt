package org.quesel.ml

import android.os.Build
import org.json.JSONObject
import org.quesel.App
import org.quesel.core.ml.PackKind
import org.quesel.core.ocr.Script

class ModelFile(val name: String, val url: String, val sha256: String, val size: Long)
class Pack(val id: String, kind: String, val title: String, val files: List<ModelFile>,
           val script: Script?, val src: String?, val tgt: String?, val engine: String? = null) {
    private val rawKind = kind
    /** The typed catalogue kind; null for a kind this build does not know (the pack is not offered). */
    val kindType = PackKind.of(kind)
    /** A text recognition pack, including a kind newer than this build (the summary counted it). */
    val isOcr get() = rawKind.startsWith("ocr")
    /** Whether the bundled bergamot engine runs this translation pack (no ONNX Runtime download). */
    val bergamot get() = engine == "bergamot"
    val size get() = files.sumOf { it.size }
}

/**
 * The pinned model catalogue in `assets/models.json`: every pack with its files, and the ONNX
 * Runtime AAR entry this phone's ABI needs. Parsed once and immutable afterwards.
 */
object ModelCatalog {
    private val root: JSONObject by lazy {
        JSONObject(App.instance.assets.open("models.json").bufferedReader().use { it.readText() })
    }

    val packs: List<Pack> by lazy {
        val arr = root.getJSONArray("packs")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val fa = o.getJSONArray("files")
            Pack(o.getString("id"), o.getString("kind"), o.getString("title"),
                (0 until fa.length()).map { j -> fa.getJSONObject(j).let { f ->
                    ModelFile(f.getString("name"), f.getString("url"), f.getString("sha256"), f.getLong("size")) } },
                Script.of(o.optString("script").ifEmpty { null }), o.optString("src").ifEmpty { null }, o.optString("tgt").ifEmpty { null },
                o.optString("engine").ifEmpty { null })
        }
    }

    private val byId: Map<String, Pack> by lazy { packs.associateBy { it.id } }
    fun pack(id: String): Pack? = byId[id]

    // ---- runtime (ONNX Runtime native engine, fetched as one entry of the official AAR) ----
    val abi: String? get() = Build.SUPPORTED_ABIS.firstOrNull { it in setOf("arm64-v8a", "x86_64") }
    private val runtimeInfo: JSONObject get() = root.getJSONObject("runtime")
    private val abiInfo: JSONObject? get() = abi?.let { runtimeInfo.optJSONObject("abis")?.optJSONObject(it) }
    val runtimeVersion: String get() = runtimeInfo.getString("version")
    val runtimeSize: Long get() = abiInfo?.optLong("size") ?: 0
    val runtimeCsize: Long get() = abiInfo?.optLong("csize") ?: 0
    /** Compressed size of the whole AAR entry, pinned to detect a changed library before inflating it. */
    val runtimeDownloadSize: Long get() = runtimeCsize
    val runtimeSha: String? get() = abiInfo?.optString("sha256")?.takeIf { it.isNotEmpty() }
    val runtimeUrl: String get() = runtimeInfo.getString("url")
    val runtimeEntry: String? get() = abiInfo?.optString("entry")?.takeIf { it.isNotEmpty() }
}
