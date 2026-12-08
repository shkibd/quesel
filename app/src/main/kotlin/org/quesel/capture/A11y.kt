package org.quesel.capture

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.view.accessibility.AccessibilityManager

/** Whether Quesel's accessibility service is enabled (bound or not). */
fun accessibilityOn(context: Context): Boolean {
    val am = context.getSystemService(AccessibilityManager::class.java)
    val me = ComponentName(context, EdgeService::class.java)
    return am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { it.resolveInfo.serviceInfo.let { s -> ComponentName(s.packageName, s.name) == me } }
}
