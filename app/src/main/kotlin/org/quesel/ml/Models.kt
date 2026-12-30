package org.quesel.ml

import org.quesel.App
import org.quesel.R
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Installed-model state and the listeners that observe changes. The catalogue is
 * [ModelCatalog], downloads and their jobs are [ModelInstaller]. Downloads start only from an
 * explicit tap in Settings or the overlay's download prompt; pack files resume with HTTP
 * Range, while the ONNX Runtime entry is fetched again.
 */
object Models {
    const val RUNTIME = "runtime"

    val packs get() = ModelCatalog.packs
    val recognizers get() = ModelCatalog.recognizers
    fun pack(id: String) = ModelCatalog.pack(id)

    val abi get() = ModelCatalog.abi
    val runtimeVersion get() = ModelCatalog.runtimeVersion
    val runtimeSize get() = ModelCatalog.runtimeSize
    val runtimeDownloadSize get() = ModelCatalog.runtimeDownloadSize
    val runtimeSha get() = ModelCatalog.runtimeSha
    fun runtimeFile() = File(dir(RUNTIME), "libonnxruntime.so")
    val runtimeInstalled get() = runtimeSha?.let { current(runtimeFile(), it) } == true

    // ---- install state ----
    private val root get() = File(App.instance.noBackupFilesDir, "models")
    fun dir(id: String) = File(root, id)
    fun file(id: String, name: String) = File(dir(id), name)
    fun installed(id: String): Boolean {
        if (id == RUNTIME) return runtimeInstalled
        if (id == QueselOcr.MODEL_DIR) return QueselOcrDownload.installed()
        QueselOcrDownload.part(id)?.let { return QueselOcrDownload.installed(it) }
        val pack = pack(id) ?: return false
        val folder = dir(id)
        return pack.files.all { current(File(folder, it.name), it.sha256) }
    }

    internal fun current(f: File, sha256: String) = ModelStamps.current(f, sha256)

    /**
     * The install state the settings pages show. It is built on the background pools: [snapshot]
     * only reads the last value (null until the warm-up finishes) and [snapshotBlocking] is for
     * IO threads. Never read model files on the UI thread to build it.
     */
    class Snapshot(val installed: Set<String>, val usedBytes: Long) {
        /** The models among them; a part of the Quesel OCR set is none of its own. */
        val count get() = installed.count { ':' !in it }
    }
    @Volatile private var snapshot: Snapshot? = null
    private val snapshotLock = Any()
    private var generation = 0L

    /** The last built snapshot, or null while the background warm-up is still running. */
    fun snapshot(): Snapshot? = snapshot

    /** Off-main only: the current snapshot, computing it if the warm-up has not stored one yet. */
    internal fun snapshotBlocking(): Snapshot {
        snapshot?.let { return it }
        val gen = synchronized(snapshotLock) { generation }
        val fresh = computeSnapshot()
        // A change during the walk wins: the invalidation schedules its own rebuild.
        synchronized(snapshotLock) { if (generation == gen) snapshot = fresh }
        return fresh
    }

    private fun computeSnapshot(): Snapshot {
        val ids = HashSet<String>()
        for (p in packs) if (installed(p.id)) ids += p.id
        if (runtimeInstalled) ids += RUNTIME
        if (QueselOcrDownload.installed()) ids += QueselOcr.MODEL_DIR
        QueselOcrDownload.installedParts().mapTo(ids) { QueselOcrDownload.id(it) }
        return Snapshot(ids, usedBytes())
    }

    /** A change may have altered the install state: drop the snapshot and rebuild it off the UI thread. */
    fun invalidate() {
        val gen = synchronized(snapshotLock) { generation++; snapshot = null; generation }
        App.bg.execute {
            val fresh = computeSnapshot()
            synchronized(snapshotLock) { if (generation == gen) snapshot = fresh }
        }
    }

    /** Hashes unstamped installed files once (see [ModelStamps]); run in the background at start. */
    fun verifyInstalled() {
        ModelStamps.verify(buildList {
            for (p in packs) {
                val folder = dir(p.id)
                for (file in p.files) add(File(folder, file.name) to file.sha256)
            }
            runtimeSha?.let { add(runtimeFile() to it) }
        })
        invalidate()
    }

    fun installedPacks(): List<Pack> {
        // Before the warm-up has run there is no snapshot: per-pack stats are cheap, the tree
        // walk is not, so the cold path skips usedBytes().
        val ids = snapshot()?.installed ?: return packs.filter { installed(it.id) }
        return packs.filter { it.id in ids }
    }

    fun usedBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Removes models of packs no longer in the catalogue (e.g. Opus-MT pairs Firefox Translations replaced). */
    fun prune() {
        val known = packs.map { it.id }.toSet() + RUNTIME + QueselOcr.MODEL_DIR
        root.listFiles()?.filter { it.isDirectory && it.name !in known }?.forEach {
            Runtime.unloadAll()
            clearReadOnly(it)
            it.deleteRecursively()
        }
        LocalOcr.invalidate()
        invalidate()
    }

    /**
     * Removes a pack's files and the model memory with it. A running download of the same pack is
     * stopped first and no new one may start until the files are gone. Unloading a translation
     * model frees ~250 MB and the delete walks hundreds of MB: both run off the UI thread, and the
     * row is refreshed by the listener when they are done. A failed delete is reported as an error
     * instead of leaving the row looking removed.
     */
    fun delete(id: String) {
        App.bg.execute {
            // Wait for the download worker to leave the files before anything touches them;
            // a second delete of the same pack has nothing left to do.
            ModelInstaller.beginDelete(id)?.whenComplete { _, _ ->
                App.bg.execute {
                    Runtime.unloadAll()
                    // Runtime.unloadAll skips the engine while a run is busy; deleting its files waits.
                    if (id == QueselOcr.MODEL_DIR) QueselOcr.unload()
                    App.io.execute {
                        var err: String? = null
                        try {
                            val dir = dir(id)
                            // Rename out of the catalogue path first: a reader or a new download
                            // can then not see a half-deleted tree. A leftover from an interrupted
                            // delete is cleared before the rename can reuse the name.
                            val trash = File(root, "$id.deleting")
                            clearReadOnly(trash)
                            trash.deleteRecursively()
                            dir.walkBottomUp().forEach { if (it.isFile) ModelStamps.forget(it) }
                            val target = if (dir.exists() && dir.renameTo(trash)) trash else dir
                            clearReadOnly(target)
                            if (!target.deleteRecursively()) err = App.instance.getString(R.string.ml_delete_failed)
                        } finally {
                            if (id == QueselOcr.MODEL_DIR) {
                                QueselOcrDownload.forgetSize()
                                QueselOcr.onModelsChanged()
                            }
                            ModelInstaller.finishDelete(id)
                            notifyChanged(id, err = err)
                        }
                    }
                }
            }
        }
    }

    /** Downloaded files are read-only; clear that recursively so the directory can be deleted. */
    private fun clearReadOnly(f: File) {
        if (f.isDirectory) f.listFiles()?.forEach { clearReadOnly(it) }
        f.setWritable(true)
    }

    // ---- progress observation (Settings UI) ----
    fun interface Listener { fun onChange(id: String, done: Long, total: Long, error: String?) }
    val listeners = CopyOnWriteArraySet<Listener>()

    /**
     * Progress and completion events. Only a completed change (no progress counts) invalidates
     * the install snapshot: the bytes of a running download are not installed state.
     */
    internal fun notifyChanged(id: String, done: Long = 0, total: Long = 0, err: String? = null) {
        if (done == 0L && total == 0L) {
            LocalOcr.invalidate() // the cached LocalOcr.ready answer depends on what is installed
            invalidate()
            // A runtime installed now is only mapped after a process restart.
            if (id == RUNTIME && runtimeInstalled) Ort.checkRuntimeRevision()
        }
        App.ui { listeners.forEach { it.onChange(id, done, total, err) } }
    }

    /** The job that fetches [id]: a part of the Quesel OCR set comes with the set's own. */
    fun job(id: String): String = if (QueselOcrDownload.part(id) != null) QueselOcr.MODEL_DIR else id

    fun running(id: String) = ModelInstaller.running(job(id))
    fun cancel(id: String) = ModelInstaller.cancel(job(id))
    fun download(id: String) {
        QueselOcrDownload.part(id)?.let { QueselOcrDownload.want(QueselOcrDownload.wanted + it) }
        ModelInstaller.download(job(id))
    }
}
