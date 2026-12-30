package org.quesel.ui

import org.quesel.ml.Models
import org.quesel.ml.QueselOcr
import org.quesel.ml.QueselOcrDownload

/** The bytes to download for the models [ids]. */
internal fun downloadSize(ids: List<String>): Long = ids.sumOf {
    when (it) {
        Models.RUNTIME -> Models.runtimeDownloadSize
        QueselOcr.MODEL_DIR -> QueselOcrDownload.downloadSize()
        else -> QueselOcrDownload.part(it)?.let { p -> QueselOcrDownload.release.archivesOf(p).sumOf { a -> a.size } } ?: Models.pack(it)?.size ?: 0L
    }
}
