package org.quesel.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import org.quesel.Prefs

/**
 * Copies text from the screen. With [Prefs.copySensitive] it is marked sensitive: Android 13+
 * then shows dots in the clipboard preview, and keyboards with a clipboard history should not
 * keep it. Off by default: the dots read as a password to anyone who copied a plain sentence.
 */
fun Context.copyText(text: String) {
    val clip = ClipData.newPlainText("text", text)
    if (Prefs.copySensitive && Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
