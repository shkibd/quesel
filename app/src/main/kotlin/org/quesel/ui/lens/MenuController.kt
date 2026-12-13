package org.quesel.ui.lens

import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.core.ui.LensLayout
import org.quesel.ui.LanguagePicker
import org.quesel.ui.LensActivity
import org.quesel.ui.LensView
import org.quesel.ui.motionDuration

/**
 * The language control and the floating text-selection bar. The language picker changes the
 * target (stored in Prefs) and this session's source; the bar is the platform's own floating
 * ActionMode, so Copy, Share and Select all behave like text in any app.
 */
class MenuController(private val activity: LensActivity, private val lens: LensView) {
    private var textBar: ActionMode? = null

    fun languageLabel(): String = LensLayout.languageLabel(activity.translateSource, Prefs.targetLang)

    /**
     * Shows the language label on the top-right chip while a translation mode is on. A translation
     * in the panel has its own source/target selector there, so the chip steps aside for it.
     */
    fun applyLanguage() {
        val label = languageLabel()
        val chip = activity.findViewById<com.google.android.material.button.MaterialButton>(R.id.lang_chip)
        chip.text = label
        chip.contentDescription = activity.getString(R.string.ov_translation_language_desc, label)
        val selectorShown = activity.sheetReady && activity.sheet.state != com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_HIDDEN &&
            activity.findViewById<View>(R.id.results).findViewWithTag<View>(LanguageSelector.TAG) != null
        chip.visibility = if (lens.modes.translate && !selectorShown) View.VISIBLE else View.GONE
    }

    /** The screen moved under the selected words: the text bar follows them. */
    fun moveTextBar() { textBar?.invalidateContentRect() }

    /** Kept for the callers that changed the language or the modes. */
    fun syncLanguage() = applyLanguage()

    /** The language picker; the target is stored in Prefs, the source lives for this overlay only. */
    fun showLanguagePicker(initialTarget: Boolean = false, after: (() -> Unit)? = null) {
        val engine = activity.translateEngine ?: runSafely { activity.sourceTranslator() }.getOrNull() ?: Prefs.translateEngine
        LanguagePicker.show(activity, engine, activity.translateSource, initialTarget = initialTarget) { source, target ->
            var changed = false
            if (target != null && Prefs.targetLang != target) { Prefs.put("target_lang", target); changed = true }
            if (target == null && activity.translateSource != source) { activity.translateSource = source; changed = true }
            syncLanguage()
            if (changed) (after ?: ::retranslate)()
        }
    }

    /** Re-runs the current translation after the source or target changed. */
    private fun retranslate() {
        when {
            lens.modes.translate -> { lens.overlays = emptyList(); activity.enterTranslate(activity.translationRoute.picked) }
            activity.selText != null -> activity.translateText(activity.selText.orEmpty(), activity.translationRoute.picked)
            activity.selRectF != null -> activity.selRectF?.let { activity.onSelection(it, SelectionAction.TRANSLATE) }
        }
    }

    /**
     * Selected words get the system's floating text-selection bar (Copy, Share, Select all…) above
     * them, like text in any app; the handles under the selection change it. Links, numbers and
     * addresses in the selection add an item that opens them.
     */
    fun showTextBar(text: String) {
        if (text.isBlank()) return
        activity.selText = text
        activity.syncSearchHint()
        textBar?.let {
            it.invalidate(); it.invalidateContentRect(); it.hide(0)
            org.quesel.ui.EntityFinder.prefetch(text) { textBar?.invalidate() }
            return
        }
        val bar = lens.startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(m: ActionMode, menu: Menu) = true
            override fun onPrepareActionMode(m: ActionMode, menu: Menu): Boolean {
                val current = activity.selText.orEmpty()
                menu.clear()
                fun add(id: Int, title: CharSequence) = menu.add(Menu.NONE, id, id, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                org.quesel.ui.EntityFinder.find(current).firstOrNull()?.let { add(0, it.label) }
                add(1, activity.getString(android.R.string.copy))
                add(2, activity.getString(R.string.ov_search))
                add(3, activity.getString(R.string.ov_translate))
                add(4, activity.getString(R.string.ov_share))
                add(5, activity.getString(android.R.string.selectAll))
                return true
            }
            override fun onActionItemClicked(m: ActionMode, item: MenuItem): Boolean {
                val current = activity.selText ?: return false
                when (item.itemId) {
                    0 -> org.quesel.ui.EntityFinder.find(current).firstOrNull()?.let { activity.entityAction(it) }
                    1 -> activity.copy(current)
                    2 -> activity.textSearch(current)
                    3 -> { activity.results.removeAllViews(); activity.translateText(current); activity.panel.raise() }
                    4 -> activity.shareText(current)
                    5 -> { lens.selectAllText(); return true }
                }
                m.finish(); return true
            }
            override fun onDestroyActionMode(m: ActionMode) { if (textBar === m) textBar = null; lens.clearTextSelection() }
            override fun onGetContentRect(m: ActionMode, v: View, out: Rect) {
                lens.textSelectionBounds()?.let { lens.mapToView(it).roundOut(out) }
            }
        }, ActionMode.TYPE_FLOATING)
        textBar = bar
        // The classifier finds dates and addresses off the main thread; re-prepare the bar when it has.
        org.quesel.ui.EntityFinder.prefetch(text) { textBar?.invalidate() }
    }

    fun dismissTextBar() { textBar?.finish() }

    fun hideTextBar() { textBar?.hide(Long.MAX_VALUE) }

    fun release() { textBar?.finish(); textBar = null }
}
