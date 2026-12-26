package org.quesel.ui

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import androidx.preference.CheckBoxPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.net.BlocklistLines
import org.quesel.core.net.BlocklistPresets
import org.quesel.net.Net

/**
 * Every blocklist on one page: the known ones and the user's own. Ticking a list downloads it (a
 * tap is the user's request, nothing is fetched in the background); a list that is not ticked is
 * not used, and its file goes when the page closes.
 */
class BlocklistsFragment : M3PreferenceFragment() {
    override val pageTitle get() = getString(R.string.set_blocklists)
    private val rows = HashMap<String, Row>()
    private lateinit var own: PreferenceCategory
    private lateinit var update: Preference

    private class Row(ctx: Context, val url: String, val about: String?) : CheckBoxPreference(ctx) {
        /** Set for a list that can be removed. */
        var onRemove: (() -> Unit)? = null

        override fun onBindViewHolder(h: PreferenceViewHolder) {
            super.onBindViewHolder(h)
            h.findViewById(R.id.remove)?.setOnClickListener { onRemove?.invoke() }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        val known = category(ctx, R.string.set_blocklists_known)
        own = category(ctx, R.string.set_blocklists_own)
        for (preset in BlocklistPresets.all) known.addPreference(row(ctx, preset.url, preset.name, preset.description))
        update = Preference(ctx).apply {
            isIconSpaceReserved = false; isPersistent = false
            title = getString(R.string.set_update_lists)
            summary = getString(R.string.set_update_lists_summary)
            setOnPreferenceClickListener { updateAll(); true }
        }
        screen.addPreference(update)
        renderOwn()
    }

    private fun category(ctx: Context, name: Int) = PreferenceCategory(ctx).apply {
        title = getString(name); isIconSpaceReserved = false
        preferenceScreen.addPreference(this)
    }

    private fun row(ctx: Context, url: String, name: String, about: String?) = Row(ctx, url, about).apply {
        key = "list_$url"
        title = name
        isPersistent = false; isIconSpaceReserved = false
        setOnPreferenceChangeListener { _, on -> switch(url, on as Boolean, known = about != null); true }
        rows[url] = this
    }

    /** The user's lists, and the row that adds one. */
    private fun renderOwn() {
        val ctx = preferenceManager.context
        own.removeAll()
        val known = BlocklistPresets.all.mapTo(HashSet()) { it.url }
        rows.keys.retainAll(known)
        for (entry in BlocklistLines.entries(Prefs.blocklistText)) if (entry.url !in known) own.addPreference(
            row(ctx, entry.url, entry.url.substringAfter("://"), null).apply {
                widgetLayoutResource = R.layout.pref_check_remove
                isSingleLineTitle = false // the end of an address tells one list from another
                onRemove = { remove(entry) }
            })
        own.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false; isPersistent = false
            title = getString(R.string.set_blocklist_add)
            summary = getString(R.string.set_blocklist_add_summary)
            setOnPreferenceClickListener { add(); true }
        })
        refresh()
    }

    /** Ticks and states of all rows. */
    private fun refresh() {
        val on = Prefs.blocklistUrls.toSet()
        for ((url, row) in rows) {
            row.isChecked = url in on
            val state = if (url in on) state(url) else null
            row.summary = listOfNotNull(row.about, state).joinToString("\n").ifEmpty { getString(R.string.set_blocklist_off) }
        }
        update.isVisible = on.isNotEmpty()
        update.isEnabled = on.none(BlocklistDownloads::isLoading)
    }

    private fun state(url: String): String {
        if (BlocklistDownloads.isLoading(url)) return getString(R.string.set_downloading)
        BlocklistDownloads.failure(url)?.let { return getString(R.string.set_blocklist_failed, it) }
        val stored = BlocklistDownloads.hosts ?: return "…"
        val hosts = stored[url] ?: return getString(
            if (BlocklistDownloads.isWaiting(url)) R.string.set_blocklist_waiting else R.string.set_blocklist_missing)
        return resources.getQuantityString(R.plurals.set_blocklist_hosts, hosts, hosts)
    }

    private fun store(text: String) {
        Prefs.put("web_block_urls", text)
        Blocklist.drop() // the settings page that listens for changes is not shown now
    }

    private fun switch(url: String, on: Boolean, known: Boolean) {
        val text = Prefs.blocklistText
        store(if (known && !on) BlocklistLines.without(text, url) else BlocklistLines.switched(text, url, on))
        if (on && BlocklistDownloads.hosts?.containsKey(url) != true) fetch(listOf(url)) else if (!on) BlocklistDownloads.forget(url)
        // After the preference took the new state itself.
        App.ui { if (isUiLive) refresh() }
    }

    private fun remove(entry: BlocklistLines.Entry) {
        val on = entry.url in Prefs.blocklistUrls
        store(BlocklistLines.without(Prefs.blocklistText, entry.url))
        BlocklistDownloads.forget(entry.url)
        renderOwn()
        snack(getString(R.string.set_blocklist_removed), getString(R.string.set_undo)) {
            store(BlocklistLines.switched(Prefs.blocklistText, entry.url, on))
            if (isUiLive) renderOwn()
        }
    }

    private fun fetch(urls: List<String>, done: (Int) -> Unit = {}) {
        val block = DownloadBlock.now() ?: return BlocklistDownloads.get(urls, done)
        BlocklistDownloads.wait(urls)
        snack(block)
    }

    private fun updateAll() = fetch(Prefs.blocklistUrls) { failures ->
        if (isUiLive) snack(if (failures == 0) getString(R.string.set_blocklists_updated)
            else resources.getQuantityString(R.plurals.set_blocklists_failed, failures, failures))
    }

    private fun add() {
        val ctx = requireContext()
        val box = LayoutInflater.from(ctx).inflate(R.layout.dialog_preference_edit, null)
        val layout = box.findViewById<TextInputLayout>(R.id.field_layout)
        val field = box.findViewById<TextInputEditText>(R.id.field)
        layout.hint = getString(R.string.set_blocklist_url)
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
        field.gravity = Gravity.TOP or Gravity.START
        val dialog = MaterialAlertDialogBuilder(ctx).setTitle(R.string.set_blocklist_add).setMessage(R.string.set_blocklist_add_dialog)
            .setView(box)
            .setPositiveButton(R.string.set_blocklist_add_button, null)
            .setNegativeButton(android.R.string.cancel, null).create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val urls = field.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (urls.isEmpty() || !urls.all(Net::isAllowedUrl)) { layout.error = getString(R.string.set_https_error); return@setOnClickListener }
                store(urls.fold(Prefs.blocklistText) { text, url -> BlocklistLines.switched(text, url, on = true) })
                dialog.dismiss()
                renderOwn()
                fetch(urls)
            }
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show(); field.requestFocus()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        listView.itemAnimator = null // a new state replaces the old one; the row must not blink
    }

    override fun onStart() {
        super.onStart()
        BlocklistDownloads.onChange = { if (isUiLive) refresh() }
        BlocklistDownloads.open()
    }

    override fun onStop() {
        BlocklistDownloads.onChange = null
        if (activity?.isChangingConfigurations != true) App.io.execute { Blocklist.prune() }
        super.onStop()
    }
}
