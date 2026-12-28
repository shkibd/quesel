package org.quesel

/**
 * The one-off start-up work, run on the IO pool: models installed before files were stamped with
 * their hash are verified once, and the on-device OCR install check is warmed.
 */
internal fun verifyInstalledModelsOnStart() {
    org.quesel.ml.QueselOcrDownload.adoptOldFolder(java.io.File(App.instance.noBackupFilesDir, "models"))
    // Models no version uses any more go at once; what they were for is offered anew.
    org.quesel.ml.ModelUpdates.noteOldModels()
    org.quesel.ml.Models.prune()
    // A failed verification only leaves files unstamped; their next use hashes and checks them,
    // so this is not user-visible: log it in debug builds and carry on.
    runSafely { org.quesel.ml.Models.verifyInstalled() }.onFailure {
        if (BuildConfig.DEBUG) android.util.Log.w("Quesel", "model verification: ${it.message}")
    }
    org.quesel.ml.LocalOcr.invalidate()
    org.quesel.ml.LocalOcr.ready // warms the cached install check off the main thread
}
