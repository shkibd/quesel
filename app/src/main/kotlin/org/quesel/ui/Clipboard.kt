package org.quesel.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import org.quesel.Prefs

/**
 * [android.content.ClipDescription.EXTRA_IS_SENSITIVE]'s wire key. The platform constant is API 33,
 * but the marker is meaningful on older versions too: keyboards that read the extras honour it.
 */
private const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"

/**
 * Copies text from the screen. With [Prefs.copySensitive] it carries the sensitive marker on every
 * Android version: Android 13+ shows dots in the clipboard preview, and keyboards that support the
 * marker should not keep it. Before 13 the platform ignores it, so only such a keyboard hides it;
 * the setting's summary says so there.
 */
fun Context.copyText(text: String) {
    val clip = ClipData.newPlainText("text", text)
    if (Prefs.copySensitive) {
        clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
