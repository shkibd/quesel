package org.quesel.ui

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.R
import org.quesel.core.net.Feature
import org.quesel.ml.Models
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.QueselOcr
import org.quesel.net.Net

/**
 * The model settings, split into short pages: this top screen only summarises them and opens
 * [ModelsTextFragment], [ModelsTranslationFragment], [ModelsEngineFragment] and
 * [ModelsGeneralFragment]. Explicit, per-pack management as before: downloads start only from a
 * tap here or in the overlay.
 */
class ModelsFragment : M3PreferenceFragment() {
    override val pageTitle get() = getString(R.string.set_on_device_models)
    private val listener = Models.Listener { _, done, total, _ -> if (done == 0L && total == 0L) refreshHeader() }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        App.bg.execute { Models.prune() }
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(entry("quick_setup", getString(R.string.set_quick_setup), QuickSetupFragment::class.java))
        screen.addPreference(entry("models_text", getString(R.string.set_text_recognition), ModelsTextFragment::class.java))
        screen.addPreference(entry("models_translation", getString(R.string.set_translation_languages), ModelsTranslationFragment::class.java))
        screen.addPreference(entry("models_engine", getString(R.string.set_opus), ModelsEngineFragment::class.java))
        screen.addPreference(entry("models_general", getString(R.string.set_general), ModelsGeneralFragment::class.java))
    }

    private fun entry(key: String, title: String, cls: Class<*>): Preference =
        Preference(preferenceManager.context).apply {
            this.key = key; this.title = title; isIconSpaceReserved = false; isPersistent = false
            fragment = cls.name
        }

    override fun onResume() { super.onResume(); Models.listeners += listener; refreshHeader() }
    override fun onPause() { super.onPause(); Models.listeners -= listener }

    /** Model stamps and the tree walk are disk work: build the summaries on the IO pool. */
    private fun refreshHeader() {
        val c = requireContext().applicationContext
        App.io.execute {
            val values = modelPageSummaries(c, Models.snapshotBlocking())
            App.ui {
                if (!isAdded) return@ui
                for ((key, summary) in values) findPreference<Preference>(key)?.summary = summary
            }
        }
    }
}

/** Shared per-pack list behaviour: one [Preference] per pack, progress, download and removal. */
abstract class ModelPackFragment : M3PreferenceFragment() {
    private val items = HashMap<String, Preference>()
    private val extras = HashMap<String, String?>()
    private val listener = Models.Listener { id, done, total, err ->
        val p = items[id] ?: return@Listener
        // Captured on the UI thread: the IO branch below must not read [extras].
        val head = rowHead(id)
        when {
            err != null -> { p.summary = head + getString(R.string.set_failed, err); onModelChanged() }
            Models.running(id) && total > 0 -> p.summary = head + getString(R.string.set_downloading_progress, (done * 100 / total).toInt(), fmt(total))
            Models.running(id) -> p.summary = head + getString(R.string.set_starting_download)
            else -> {
                // The job is gone (removed before this event): read the final state off the UI thread.
                val app = requireContext().applicationContext
                App.io.execute {
                    val text = head + describeBlocking(app, id)
                    App.ui { if (isAdded) { p.summary = text; onModelChanged() } }
                }
            }
        }
    }

    protected fun fmt(b: Long) = Formatter.formatShortFileSize(requireContext(), b)

    /** A row's description line, kept above every state line as [item] lays the row out. */
    private fun rowHead(id: String) = extras[id]?.let { "$it\n" } ?: ""

    /** The last snapshot is enough for a row; a cold row shows "download" until the IO refresh. */
    private fun installedNow(id: String) = Models.snapshot()?.installed?.contains(id) == true

    protected fun describe(ctx: Context, id: String): String = describeModel(ctx, id, installedNow(id))
    private fun describeBlocking(ctx: Context, id: String) = describeModel(ctx, id, id in Models.snapshotBlocking().installed)

    /** A pack row; [extra] is the pack's description, above the install state. */
    protected fun item(id: String, title: String, extra: String?, installed: Boolean? = null): Preference {
        // The fragment's context, read outside apply: in there `preferenceManager` is the new row's
        // own, which stays null until the row is added to a screen.
        val ctx = preferenceManager.context
        val p = Preference(ctx).apply {
            key = "pack_$id"; this.title = title; isIconSpaceReserved = false; isPersistent = false
            summary = (extra?.let { "$it\n" } ?: "") + describeModel(ctx, id, installed ?: installedNow(id))
            setOnPreferenceClickListener { onTap(id, title); true }
        }
        items[id] = p
        extras[id] = extra
        return p
    }

    private fun onTap(id: String, title: String) {
        val ctx = requireContext()
        when {
            Models.running(id) -> MaterialAlertDialogBuilder(ctx).setTitle(title).setMessage(R.string.set_cancel_download_message)
                .setPositiveButton(R.string.set_cancel_download) { _, _ -> Models.cancel(id) }.setNegativeButton(R.string.set_keep, null).show()
            Models.installed(id) -> MaterialAlertDialogBuilder(ctx).setTitle(title).setMessage(R.string.set_remove_model_message)
                .setPositiveButton(R.string.set_remove) { _, _ -> items[id]?.summary = rowHead(id) + getString(R.string.set_removing); Models.delete(id) }
                .setNegativeButton(R.string.set_cancel, null).show()
            else -> {
                val size = when (id) {
                    Models.RUNTIME -> Models.runtimeDownloadSize
                    QueselOcr.MODEL_DIR -> QueselOcrDownload.cachedSize()
                    else -> Models.pack(id)?.size ?: 0
                }
                val blocked = !Net.allowed(Feature.MODELS)
                MaterialAlertDialogBuilder(ctx).setTitle(title)
                    .setMessage(getString(R.string.set_download_now, if (size > 0) fmt(size) else title) + if (blocked) getString(R.string.set_download_blocked_message) else "")
                    .setPositiveButton(R.string.set_download) { _, _ -> Models.download(id) }.setNegativeButton(R.string.set_cancel, null).show()
            }
        }
    }

    /** Called after a download or removal finished, and on every resume. */
    protected open fun onModelChanged() {}

    /** A page rebuild starts a new set of rows; the old preferences must not receive updates. */
    protected fun resetItems() { items.clear(); extras.clear() }

    /** Rows are rebuilt from the snapshot off the UI thread, so a change while paused is not stale. */
    private fun refreshItemSummaries() {
        val ctx = requireContext().applicationContext
        val ids = items.keys.toList()
        val extra = HashMap(extras)
        App.io.execute {
            val s = Models.snapshotBlocking()
            val texts = ids.associateWith { (extra[it]?.let { e -> "$e\n" } ?: "") + describeModel(ctx, it, it in s.installed) }
            App.ui { if (isAdded) for ((id, text) in texts) items[id]?.summary = text }
        }
    }

    /** Adds a titled category to [screen] and fills it with [build]. */
    protected fun category(screen: androidx.preference.PreferenceScreen, title: String, build: PreferenceCategory.() -> Unit): PreferenceCategory =
        PreferenceCategory(preferenceManager.context).apply {
            this.title = title
            isIconSpaceReserved = false
            screen.addPreference(this)
        }.also { build.invoke(it) }

    override fun onResume() {
        super.onResume()
        Models.listeners += listener
        onModelChanged()
        refreshItemSummaries()
    }
    override fun onPause() { super.onPause(); Models.listeners -= listener }
}
