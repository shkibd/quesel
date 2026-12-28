package org.quesel.ml

import java.io.File
import org.quesel.BuildConfig
import org.quesel.Prefs
import org.quesel.core.ml.ModelState
import org.quesel.core.ml.PackKind
import org.quesel.core.settings.OcrEngine

/**
 * What to do about the models an older version of the app left on the phone. Files no version can
 * use any more go by themselves ([Models.prune]); a model with a newer version, or one nothing
 * uses, is offered on the quick setup page, since a download only ever starts from a tap.
 */
internal object ModelUpdates {
    enum class Kind {
        /** On the phone in an older version. */
        OUTDATED,
        /** Takes the place of what an older app version used. */
        SUCCESSOR,
        /** Installed, but nothing uses it with the present settings. */
        UNUSED,
    }

    /** One offer for the models [ids]; [bytes] is the size of its download, or of what a removal frees. */
    class Item(val ids: List<String>, val kind: Kind, val bytes: Long)

    /** The version of the app that ran last; missing in versions before this setting. */
    private const val VERSION = "app_version"
    /** Successors still to be offered: pack ids. */
    private const val OFFERS = "model_offers"
    /** The object detector of 0.1.0 to 0.1.3. */
    private const val OLD_OBJECTS = "select-picodet"

    /** Called at every start, after the settings were carried over; [fresh]: the app never ran before. */
    fun appStarted(fresh: Boolean) {
        val before = Prefs.sp.all[VERSION] as? Int ?: 0
        if (before == BuildConfig.VERSION_CODE) return
        if (!fresh && before == 0) {
            // The words of the screen being ready at once is what the overlay is now built around.
            Prefs.put("pre_read", true)
            if (Prefs.ocrEngine == OcrEngine.CLASSIC) offer(QueselOcr.MODEL_DIR, true)
        }
        Prefs.put(VERSION, BuildConfig.VERSION_CODE)
    }

    /** Before the old folders go ([Models.prune]): what they were for has a successor. Not on the main thread. */
    fun noteOldModels() {
        if (Models.dir(OLD_OBJECTS).isDirectory) offer(Outlines.PACK, true)
    }

    private val offers: Set<String> get() = (Prefs.sp.all[OFFERS] as? Set<*>).orEmpty().mapNotNullTo(HashSet()) { it as? String }

    @Synchronized
    private fun offer(id: String, on: Boolean) {
        val now = offers
        if (id in now != on) Prefs.put(OFFERS, if (on) now + id else now - id)
    }

    /** The user does not want this successor. */
    fun decline(item: Item) = item.ids.forEach { offer(it, false) }

    /** A download has finished: a successor that was offered takes over. */
    fun installed(id: String) {
        if (id !in offers) return
        offer(id, false)
        if (id == QueselOcr.MODEL_DIR) Prefs.put("ocr_engine", OcrEngine.QUESEL_OCR.wire)
    }

    /** Everything to offer now. Reads the model folders: not on the main thread. */
    fun find(): List<Item> {
        val here = Models.snapshotBlocking().installed
        val old = Models.packs.filter { it.id !in here && it.downloadable && ModelState.outdated(stamps(Models.dir(it.id)), it.files.associate { f -> f.name to f.sha256 }) }
        val ocr = QueselOcrDownload.outdated()
        val successors = offers.filter { id -> id !in here && old.none { it.id == id } && when (id) {
            Outlines.PACK -> Prefs.smartSelect && Models.pack(id)?.downloadable == true
            QueselOcr.MODEL_DIR -> Prefs.ocrEngine == OcrEngine.CLASSIC && !ocr
            else -> false
        } }
        val onRuntime = Models.packs.filter { it.kindType == PackKind.MT && !it.bergamot }.mapTo(HashSet()) { it.id }
        val unused = ModelState.unused(here, Models.packs.filter { it.isOcr }.mapTo(HashSet()) { it.id },
            Prefs.ocrEngine == OcrEngine.QUESEL_OCR && QueselOcr.MODEL_DIR in here && !ocr, Models.RUNTIME, onRuntime)
        return buildList {
            if (ocr) add(Item(listOf(QueselOcr.MODEL_DIR), Kind.OUTDATED, QueselOcrDownload.missingSize()))
            for (p in old) add(Item(listOf(p.id), Kind.OUTDATED, p.size))
            for (id in successors) add(Item(listOf(id), Kind.SUCCESSOR, Models.pack(id)?.size ?: QueselOcrDownload.missingSize()))
            val packs = unused - Models.RUNTIME
            if (packs.isNotEmpty()) add(Item(packs.sorted(), Kind.UNUSED, packs.sumOf(::used)))
            if (Models.RUNTIME in unused) add(Item(listOf(Models.RUNTIME), Kind.UNUSED, used(Models.RUNTIME)))
        }
    }

    /** How many of them bring something newer; what is only unused can wait. */
    fun count(): Int = find().count { it.kind != Kind.UNUSED }

    private fun used(id: String) = Models.dir(id).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** The checksums of the files in [folder], by their path in it. */
    fun stamps(folder: File): Map<String, String> = folder.walkTopDown()
        .filter { it.name.endsWith(STAMP) && File(it.path.removeSuffix(STAMP)).isFile }
        .associate { it.relativeTo(folder).path.removeSuffix(STAMP).replace(File.separatorChar, '/') to it.readText() }

    private const val STAMP = ".sha256"
}
