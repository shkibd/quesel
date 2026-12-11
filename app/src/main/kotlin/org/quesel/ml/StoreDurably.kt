package org.quesel.ml

import org.quesel.App
import org.quesel.R
import org.quesel.core.io.replaceDurably
import java.io.File
import java.io.IOException

/** [replaceDurably] with the "could not store" message the model screens show for a failed write. */
internal fun File.storeDurably(bytes: ByteArray) {
    try {
        replaceDurably(bytes)
    } catch (e: IOException) {
        throw IOException(App.instance.getString(R.string.ml_could_not_store, name), e)
    }
}
