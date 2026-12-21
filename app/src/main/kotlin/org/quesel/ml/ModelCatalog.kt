package org.quesel.ml

import android.os.Build
import org.json.JSONObject
import org.quesel.App
import org.quesel.BuildConfig
import org.quesel.core.ml.PackKind
import org.quesel.core.ocr.Script
import org.quesel.core.ocr6t.Ocr6tManifest

class ModelFile(val name: String, val url: String, val sha256: String, val size: Long)
class Pack(val id: String, kind: String, val title: String, val files: List<ModelFile>,
           val script: Script?, val src: String?, val tgt: String?, val engine: String? = null) {
    /** The typed catalogue kind; null for a kind this build does not know (the pack is not offered). */
    val kindType = PackKind.of(kind)
    /** A text recognition pack, including a kind newer than this build (the summary counted it). */
    val isOcr = kind.startsWith("ocr")
    /** Whether the bundled bergamot engine runs this translation pack (no ONNX Runtime download). */
    val bergamot get() = engine == "bergamot"
    val size = files.sumOf { it.size }
    /** False for a pack from the project's own model host in a build that has none configured. */
    val downloadable = files.all { it.url.isNotEmpty() }
}

/**
 * The pinned model catalogue in `assets/models.json`: every pack with its files, and the ONNX
 * Runtime AAR entry this phone's ABI needs. Parsed once and immutable afterwards.
 */
object ModelCatalog {
    private class Catalog(val packs: List<Pack>, val runtime: JSONObject)

    private val catalog by lazy {
        val root = JSONObject(App.instance.assets.open("models.json").bufferedReader().use { it.readText() })
        val arr = root.getJSONArray("packs")
        val packs = List(arr.length()) { i ->
            val o = arr.getJSONObject(i); val fa = o.getJSONArray("files")
            Pack(o.getString("id"), o.getString("kind"), o.getString("title"),
                List(fa.length()) { j -> fa.getJSONObject(j).let { f ->
                    ModelFile(f.getString("name"), address(f.getString("url")), f.getString("sha256"), f.getLong("size")) } },
                Script.of(o.optString("script").ifEmpty { null }), o.optString("src").ifEmpty { null }, o.optString("tgt").ifEmpty { null },
                o.optString("engine").ifEmpty { null })
        }
        Catalog(packs, root.getJSONObject("runtime"))
    }

    /** A relative address is a file on the project's own model host, the one the ocr6t models come from; empty when the build has none. */
    private fun address(url: String): String = when {
        "://" in url -> url
        BuildConfig.OCR6T_BASE_URL.isEmpty() -> ""
        else -> Ocr6tManifest.downloadUrl(BuildConfig.OCR6T_BASE_URL, url)
    }

    val packs get() = catalog.packs
    val recognizers by lazy { packs.filter { it.kindType == PackKind.OCR_REC } }
    private val byId: Map<String, Pack> by lazy { packs.associateBy { it.id } }
    fun pack(id: String): Pack? = byId[id]

    // ---- runtime (ONNX Runtime native engine, fetched as one entry of the official AAR) ----
    val abi: String? get() = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
    private val runtimeInfo: JSONObject get() = catalog.runtime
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
