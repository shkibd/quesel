package org.quesel.capture

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityManager

/** Whether Quesel's accessibility service is running: switched on and bound by the system. */
fun accessibilityOn(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java)
    val me = ComponentName(context, EdgeService::class.java)
    return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.let { s -> ComponentName(s.packageName, s.name) == me } }
}

/** What the setup row tells the user about the accessibility service. */
enum class A11yState {
    RUNNING,
    /**
     * Switched on in the system settings but not running: after the app crashed, Android waits
     * (30 minutes, then longer) before it starts the service again. Turning it off and on
     * starts it at once.
     */
    STOPPED,
    OFF,
}

fun accessibilityState(context: Context): A11yState {
    if (accessibilityOn(context)) return A11yState.RUNNING
    val me = ComponentName(context, EdgeService::class.java)
    val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    return if (enabled.split(':').any { ComponentName.unflattenFromString(it) == me }) A11yState.STOPPED else A11yState.OFF
}
