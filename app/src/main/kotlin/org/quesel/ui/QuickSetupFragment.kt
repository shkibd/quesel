package org.quesel.ui

import android.content.Intent
import android.os.Bundle
import android.os.LocaleList
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.capture.A11yState
import org.quesel.capture.accessibilityState
import org.quesel.core.ml.PackKind
import org.quesel.core.mt.MtLanguages
import org.quesel.core.net.Feature
import org.quesel.core.ocr.Script
import org.quesel.core.settings.AfterSelection
import org.quesel.core.settings.OcrEngine
import org.quesel.core.settings.QuickSetup
import org.quesel.ml.BergamotModel
import org.quesel.ml.LocalOcr
import org.quesel.ml.ModelUpdates
import org.quesel.ml.Models
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.QueselOcr
import org.quesel.ml.Outlines
import org.quesel.net.Net
import org.quesel.ui.lens.nativeResults

/**
 * The page the top settings row opens until Quesel can work: the accessibility service, and the
 * models the phone's languages call for (OCR scripts, translation into the target language,
 * object selection), checked by default and downloaded with one tap. Downloads run in the
 * installer, so leaving the page does not stop them.
 */
class QuickSetupFragment : Fragment(R.layout.fragment_quick_setup) {
    /** One offered pack; [script] is the OCR script it reads, null for any other model. */
    private class Offer(val id: String, val title: String, val size: Long, val script: Script?, val suggested: Boolean)

    private var offers: List<Offer> = emptyList()
    private var installed: Set<String> = emptySet()
    /** The user's own ticks, by pack id: they survive a reload and a rotation. */
    private val choice = HashMap<String, Boolean>()
    /** Packs started from this page that have not finished yet, with the bytes each has done. */
    private val tracking = LinkedHashMap<String, Long>()
    private val failed = HashMap<String, String>()
    private var updates: ModelUpdatesCard? = null
    /** Guards a background load against an older one finishing later. */
    private var loadGen = 0

    private val listener = Models.Listener { id, done, total, err ->
        if (view == null) return@Listener
        if (id !in tracking) { if (done == 0L && !Models.running(id)) reload(); return@Listener } // removed
        when {
            err != null -> { failed[id] = err; tracking -= id; reload() }
            Models.running(id) -> {
                tracking[id] = done
                updates?.progress(id, if (total > 0) (done * 100 / total).toInt() else null, total)
                showProgress()
            }
            else -> { tracking -= id; reload() } // finished: the snapshot says whether it installed
        }
    }

    private fun checked(o: Offer) = o.id in installed || (choice[o.id] ?: o.suggested)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(STATE_ON)?.forEach { choice[it] = true }
        savedInstanceState?.getStringArrayList(STATE_OFF)?.forEach { choice[it] = false }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_ON, ArrayList(choice.filterValues { it }.keys))
        outState.putStringArrayList(STATE_OFF, ArrayList(choice.filterValues { !it }.keys))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<MaterialButton>(R.id.service_button).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        view.findViewById<MaterialButton>(R.id.ocr_more).setOnClickListener { (activity as? SettingsActivity)?.open(ModelsTextFragment()) }
        view.findViewById<MaterialButton>(R.id.mt_more).setOnClickListener { (activity as? SettingsActivity)?.open(ModelsTranslationFragment()) }
        view.findViewById<MaterialButton>(R.id.setup_done).setOnClickListener { parentFragmentManager.popBackStack() }
        view.findViewById<MaterialButton>(R.id.setup_download).setOnClickListener { download() }
        updates = ModelUpdatesCard(this, view, ::start, ::reload)
        // Whether a circled area is searched as an image right away; off reads its text first.
        bindSwitch(view, R.id.after_select_row, R.string.set_setup_image_search, R.string.set_setup_image_search_summary, Prefs.afterSelection == AfterSelection.IMAGE) {
            Prefs.put("after_select", if (it) AfterSelection.IMAGE.wire else AfterSelection.TEXT.wire)
        }
        bindSwitch(view, R.id.pre_read_row, R.string.set_pre_read, R.string.set_pre_read_summary, Prefs.preRead) { Prefs.put("pre_read", it) }
        bindSwitch(view, R.id.native_row, R.string.set_native_results, R.string.set_native_results_summary, Prefs.nativeResults) { Prefs.put("google_native", it) }
    }

    override fun onDestroyView() { super.onDestroyView(); updates = null }

    /** A setting on this page: the row [row] and its switch, as a tap on either. */
    private fun bindSwitch(view: View, row: Int, title: Int, summary: Int, on: Boolean, change: (Boolean) -> Unit) {
        val at = view.findViewById<View>(row)
        val toggle = at.findViewById<MaterialSwitch>(R.id.switch_toggle)
        // The rows share their views' ids: the state saved by id would be that of the last one.
        toggle.isSaveEnabled = false
        at.findViewById<TextView>(R.id.switch_title).setText(title)
        at.findViewById<TextView>(R.id.switch_summary).setText(summary)
        toggle.contentDescription = getString(title)
        toggle.isChecked = on
        toggle.setOnCheckedChangeListener { _, checked -> change(checked) }
        at.setOnClickListener { toggle.toggle() }
    }

    override fun onResume() {
        super.onResume()
        activity?.title = getString(R.string.set_quick_setup)
        Models.listeners += listener
        showService()
        reload() // back from the system settings or a models page: either may have changed
    }

    override fun onPause() { super.onPause(); Models.listeners -= listener }

    private fun showService() {
        val root = view ?: return
        val state = accessibilityState(requireContext())
        root.findViewById<TextView>(R.id.service_state).text = getString(when (state) {
            A11yState.RUNNING -> R.string.set_a11y_on
            A11yState.STOPPED -> R.string.set_a11y_stopped_hint
            A11yState.OFF -> R.string.set_setup_service_off
        })
        root.findViewById<View>(R.id.service_button).visibility = if (state == A11yState.RUNNING) View.GONE else View.VISIBLE
    }

    /** The install state is disk work: read it on the IO pool, then rebuild the rows. */
    private fun reload() {
        val my = ++loadGen
        App.io.execute {
            val ids = Models.snapshotBlocking().installed
            val items = ModelUpdates.find()
            App.ui { if (isAdded && view != null && my == loadGen) build(ids, items) }
        }
    }

    private fun build(ids: Set<String>, items: List<ModelUpdates.Item>) {
        installed = ids
        val locales = LocaleList.getDefault()
        val languages = (0 until locales.size()).map { locales[it].let { l -> MtLanguages.code(l.language, l.script, l.country) } }
        val target = Prefs.targetLang
        val suggestedScripts = QuickSetup.scripts(languages)
        // Scripts already switched on elsewhere are shown too, so the page writes the whole choice.
        val scripts = (suggestedScripts + Prefs.ocrScriptSet).distinct()
        val ocr = if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) {
            // Script.LATIN only keeps the row in the OCR group; LocalOcr.packs returns the Quesel OCR set for it.
            listOf(Offer(QueselOcr.MODEL_DIR, getString(R.string.set_quesel_ocr_model_title), QueselOcrDownload.cachedSize(), Script.LATIN, true))
        } else scripts.mapNotNull { s ->
            Models.recognizers.firstOrNull { it.script == s }
                ?.let { Offer(it.id, it.title, it.size, s, s in suggestedScripts) }
        }
        val pairs = if (BergamotModel.available) QuickSetup.translations(languages, target) else emptyList()
        val mt = pairs.mapNotNull { (s, t) ->
            Models.packs.firstOrNull { it.kindType == PackKind.MT && it.bergamot && it.src == s && it.tgt == t }
                ?.let { Offer(it.id, it.title, it.size, null, true) }
        }
        val extra = listOfNotNull(Models.pack(Outlines.PACK)?.takeIf { it.downloadable || Outlines.ready }?.let {
            Offer(it.id, getString(R.string.set_setup_object_model), it.size, null, Prefs.smartSelect)
        })
        offers = ocr + mt + extra
        // Events are missed while the page is paused: a download that ended meanwhile is let go,
        // and one still running (the page was left and opened again) is followed again.
        tracking.keys.retainAll { Models.running(it) }
        for (id in wanted() + items.flatMap { it.ids }) if (id !in tracking && Models.running(id)) tracking[id] = 0L

        val root = view ?: return
        root.findViewById<TextView>(R.id.ocr_detail).text =
            if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) getString(R.string.set_setup_text_detail_quesel_ocr)
            else getString(R.string.set_setup_text_detail, size(packSize(LocalOcr.detector)))
        root.findViewById<TextView>(R.id.mt_detail).text = when {
            !BergamotModel.available -> getString(R.string.set_not_available_cpu, Models.abi ?: getString(R.string.set_unknown))
            target != "en" -> getString(R.string.set_setup_translation_detail, Locale.forLanguageTag(target).displayLanguage)
            mt.isNotEmpty() -> getString(R.string.set_setup_translation_others)
            else -> getString(R.string.set_setup_translation_none)
        }
        updates?.show(items)
        rows()
    }

    private fun rows() {
        val root = view ?: return
        fill(root.findViewById(R.id.ocr_list), offers.filter { it.script != null })
        fill(root.findViewById(R.id.mt_list), offers.filter { it.script == null && it.id != Outlines.PACK })
        fill(root.findViewById(R.id.extra_list), offers.filter { it.id == Outlines.PACK })
        showProgress()
    }

    private fun fill(list: LinearLayout, items: List<Offer>) {
        list.removeAllViews()
        for (o in items) {
            val row = layoutInflater.inflate(R.layout.item_setup_pack, list, false)
            val box = row.findViewById<MaterialCheckBox>(R.id.pack_check)
            row.findViewById<TextView>(R.id.pack_title).text = o.title
            row.findViewById<TextView>(R.id.pack_summary).text = when {
                o.id in installed -> getString(R.string.set_installed)
                o.id in failed -> getString(R.string.set_failed, failed[o.id])
                o.id in tracking -> getString(R.string.set_starting_download)
                else -> size(o.size)
            }
            box.isChecked = checked(o)
            // An installed pack is managed on the models pages; here it only shows as done.
            row.isEnabled = o.id !in installed; box.isEnabled = row.isEnabled
            row.setOnClickListener {
                choice[o.id] = !checked(o)
                box.isChecked = checked(o)
                showProgress()
            }
            // The row is the control: TalkBack reads it as one check box with its title and size.
            row.accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = CheckBox::class.java.name
                    info.isCheckable = true
                    info.isChecked = box.isChecked
                }
            }
            list.addView(row)
        }
    }

    /** The packs the ticks ask for, installed or not: OCR's own set for the ticked scripts, then the rest. */
    private fun wanted(): List<String> {
        val scripts = offers.filter { it.script != null && checked(it) }.mapNotNullTo(LinkedHashSet()) { it.script }
        val ocr = if (scripts.isEmpty()) emptyList() else LocalOcr.packs(scripts)
        return (ocr + offers.filter { it.script == null && checked(it) }.map { it.id }).distinct()
    }

    private fun packSize(id: String) = when (id) {
        QueselOcr.MODEL_DIR -> QueselOcrDownload.cachedSize()
        Models.RUNTIME -> Models.runtimeDownloadSize
        else -> Models.pack(id)?.size ?: 0L
    }

    private fun showProgress() {
        val root = view ?: return
        val state = root.findViewById<TextView>(R.id.download_state)
        val bar = root.findViewById<LinearProgressIndicator>(R.id.download_progress)
        val button = root.findViewById<MaterialButton>(R.id.setup_download)
        val missing = wanted().filter { it !in installed }
        if (tracking.isNotEmpty()) {
            val total = tracking.keys.sumOf(::packSize)
            val done = tracking.entries.sumOf { (id, d) -> d.coerceAtMost(packSize(id)) }
            bar.visibility = View.VISIBLE
            state.visibility = View.VISIBLE
            if (total > 0) {
                bar.isIndeterminate = false
                bar.setProgressCompat((done * 1000 / total).toInt(), true)
                state.text = getString(R.string.set_setup_downloading, size(done), size(total))
            } else {
                bar.isIndeterminate = true
                state.text = getString(R.string.set_starting_download)
            }
            button.isEnabled = false
            return
        }
        bar.visibility = View.GONE
        val bytes = missing.sumOf(::packSize)
        // With nothing left to fetch the button goes, and Done is the way on.
        button.isEnabled = true
        button.visibility = if (missing.isEmpty()) View.GONE else View.VISIBLE
        button.text = if (bytes > 0) getString(R.string.set_setup_download, size(bytes)) else getString(R.string.set_download)
        val lastFailure = failed.entries.lastOrNull { it.key !in installed }
        state.text = when {
            lastFailure != null -> getString(R.string.set_setup_failed, if (lastFailure.key == QueselOcr.MODEL_DIR) getString(R.string.set_quesel_ocr_model_title) else Models.pack(lastFailure.key)?.title ?: lastFailure.key, lastFailure.value)
            missing.isNotEmpty() -> if (Net.allowed(Feature.MODELS)) "" else getString(R.string.set_download_prompt_blocked).trim()
            wanted().isEmpty() -> getString(R.string.set_setup_nothing)
            else -> getString(R.string.set_setup_all_installed)
        }
        state.visibility = if (state.text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun download() {
        val scripts = offers.filter { it.script != null && checked(it) }.mapNotNull { it.script }
        // The ticked scripts become the ones OCR reads; with none ticked the setting stays as it was.
        if (scripts.isNotEmpty()) Prefs.put("ocr_scripts", scripts.map { it.id }.toSet())
        start(wanted().filter { it !in installed })
    }

    private fun start(ids: List<String>) {
        failed.clear()
        for (id in ids) {
            tracking[id] = 0L
            Models.download(id) // a pack already downloading is left to its running job
        }
        rows()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(requireContext(), bytes)

    private companion object {
        const val STATE_ON = "setup_on"
        const val STATE_OFF = "setup_off"
    }
}
