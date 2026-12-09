package org.quesel.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.core.capture.TriggerEdge
import org.quesel.core.settings.BubbleStyle
import org.quesel.capture.Triggers

/** Activation page: bubble style, the assistant row and the per-trigger list. */
internal fun SectionFragment.setupActivation() {
    findPreference<ListPreference>("bubble_style")?.setOnPreferenceChangeListener { _, v ->
        if (v != BubbleStyle.SYSTEM.wire || Build.VERSION.SDK_INT < 33 ||
            requireContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) true
        else { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS); false }
    }
    findPreference<Preference>("assistant")?.setOnPreferenceClickListener {
        val rm = requireContext().getSystemService(android.app.role.RoleManager::class.java)
        val intent = rm?.createRequestRoleIntent(android.app.role.RoleManager.ROLE_ASSISTANT)
            ?: Intent(Settings.ACTION_SETTINGS)
        // A device without an assistant role may not resolve the request: Settings is the
        // expected fallback and nothing needs to be shown.
        if (runCatching { startActivity(intent) }.isFailure) runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        true
    }
}

/** Activation: one entry per screen-edge trigger, each opening [TriggerFragment]. */
internal fun SectionFragment.refreshTriggerList() {
    val cat = findPreference<PreferenceCategory>("trigger_list") ?: return
    Triggers.migrate()
    for (i in cat.preferenceCount - 1 downTo 0) cat.getPreference(i).takeIf { it.key != "trigger_add" }?.let { cat.removePreference(it) }
    Triggers.all.forEachIndexed { n, t ->
        cat.addPreference(Preference(requireContext()).apply {
            key = "trigger_item_${t.id}"; order = n; isIconSpaceReserved = false
            title = "Trigger ${n + 1}"; summary = t.describe()
            fragment = TriggerFragment::class.java.name
            extras.putString("id", t.id)
        })
    }
    cat.findPreference<Preference>("trigger_add")?.apply {
        order = 1000
        setOnPreferenceClickListener {
            val edges = TriggerEdge.entries
            MaterialAlertDialogBuilder(requireContext()).setTitle("New trigger on which edge?")
                .setItems(edges.map { it.label }.toTypedArray()) { _, w -> Triggers.add(edges[w]); refreshTriggerList() }.show()
            true
        }
    }
}
