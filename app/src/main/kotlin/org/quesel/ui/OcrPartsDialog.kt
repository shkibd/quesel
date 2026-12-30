package org.quesel.ui

import android.content.Context
import android.text.format.Formatter
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.R
import org.quesel.core.queselocr.QueselOcrPart
import org.quesel.ml.Models
import org.quesel.ml.QueselOcr
import org.quesel.ml.QueselOcrDownload

/** Picks the parts of the Quesel OCR set to have on the phone: new ones are downloaded, unticked ones removed. */
internal object OcrPartsDialog {
    /** Which parts are here is disk work, so the list opens a moment later. [refused] is told why nothing can be downloaded. */
    fun show(page: M3PreferenceFragment, refused: (DownloadBlock) -> Unit) {
        val c = page.requireContext()
        App.io.execute {
            val here = QueselOcrDownload.installedParts()
            App.ui { if (page.isAdded) open(c, here, refused) }
        }
    }

    private fun open(c: Context, here: Set<QueselOcrPart>, refused: (DownloadBlock) -> Unit) {
        val parts = QueselOcrPart.entries
        // A download that was stopped goes on where it was: what it was to bring is still ticked.
        val picked = (here + QueselOcrDownload.wanted).toMutableSet()
        val rows = parts.map { c.getString(R.string.set_ocr_parts_with_size, OcrParts.title(c, it),
            // The size stays on one line.
            Formatter.formatShortFileSize(c, downloadSize(listOf(QueselOcrDownload.id(it)))).replace(' ', '\u00a0')) }
        MaterialAlertDialogBuilder(c).setTitle(R.string.set_ocr_parts)
            .setMultiChoiceItems(rows.toTypedArray(), BooleanArray(parts.size) { parts[it] in picked }) { _, at, on ->
                if (on) picked += parts[at] else picked -= parts[at]
            }
            .setNegativeButton(R.string.set_cancel, null)
            .setPositiveButton(R.string.set_ocr_parts_apply) { _, _ ->
                // Removing needs no network, and goes on without the parts that cannot be fetched now.
                val block = if (here.containsAll(picked)) null else DownloadBlock.now()
                QueselOcrDownload.want(if (block == null) picked else picked intersect here)
                block?.let(refused)
                if (block == null || !picked.containsAll(here)) Models.download(QueselOcr.MODEL_DIR)
            }.show()
    }
}
