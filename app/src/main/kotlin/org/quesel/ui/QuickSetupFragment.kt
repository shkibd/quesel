package org.quesel.ui

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.fragment.app.Fragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.util.Locale
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.core.ml.BatchProgress
import org.quesel.core.settings.OcrEngine
import org.quesel.ml.BergamotModel
import org.quesel.ml.LocalOcr
import org.quesel.ml.ModelUpdates
import org.quesel.ml.Models
import org.quesel.ml.QueselOcrDownload
import org.quesel.ml.QueselOcr
import org.quesel.ui.lens.nativeResults

/**
 * The page behind the top settings row: the accessibility service, the models the phone's
 * languages call for (OCR scripts, translation into the target language, object selection),
 * checked by default and downloaded with one tap, and the first choices. Downloads run in the
 * installer, so leaving the page does not stop them.
 */
class QuickSetupFragment : Fragment(R.layout.fragment_quick_setup) {
    private var offers: List<SetupOffer> = emptyList()
    private var installed: Set<String> = emptySet()
    /** The user's own ticks, by pack id: they survive a reload and a rotation. */
    private val choice = HashMap<String, Boolean>()
    /** The downloads that run, and the ones that finished beside them. */
    private val batch = BatchProgress()
    /** Why a download failed, by its job. */
    private val failed = HashMap<String, String>()
    private var everyScript = false
    /** Mark the choices the user has not seen before; for the whole visit, also through a rotation. */
    private var news = false
    private var selection: SetupSelection? = null
    private var updates: ModelUpdatesCard? = null
    /** Whether text can be read, from the last background look (none yet: assume so). */
    private var ocrReady = true
    /** One later look at a stopped service per visit. */
    private var rechecked = false
    private val recheck = Runnable { if (isAdded) showService() }
    /** Guards a background load against an older one finishing later. */
    private var loadGen = 0

    private val listener = Models.Listener { id, done, total, err ->
        if (view == null) return@Listener
        if (id !in batch) { if (done == 0L && !Models.running(id)) reload(); return@Listener } // removed
        when {
            err != null -> { failed[id] = err; batch.dropped(id); reload() }
            Models.running(id) -> {
                batch.progress(id, done, total)
                updates?.progress(id, if (total > 0) (done * 100 / total).toInt() else null, total)
                showProgress()
            }
            else -> { batch.finished(id); reload() } // the snapshot says whether it installed
        }
    }

    private fun checked(o: SetupOffer) = o.id in installed || (choice[o.id] ?: o.suggested)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getStringArrayList(STATE_ON)?.forEach { choice[it] = true }
        savedInstanceState?.getStringArrayList(STATE_OFF)?.forEach { choice[it] = false }
        everyScript = savedInstanceState?.getBoolean(STATE_ALL) ?: false
        news = savedInstanceState?.getBoolean(STATE_NEWS) ?: SetupNews.pending
        SetupNews.seen()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(STATE_ON, ArrayList(choice.filterValues { it }.keys))
        outState.putStringArrayList(STATE_OFF, ArrayList(choice.filterValues { !it }.keys))
        outState.putBoolean(STATE_ALL, everyScript)
        outState.putBoolean(STATE_NEWS, news)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        view.findViewById<MaterialButton>(R.id.service_button).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        view.findViewById<MaterialButton>(R.id.ocr_more).setOnClickListener {
            if (Prefs.ocrEngine == OcrEngine.QUESEL_OCR) { everyScript = true; rows() } else open(ModelsTextFragment())
        }
        view.findViewById<MaterialButton>(R.id.mt_more).setOnClickListener { open(ModelsTranslationFragment()) }
        view.findViewById<MaterialButton>(R.id.setup_done).setOnClickListener { parentFragmentManager.popBackStack() }
        view.findViewById<MaterialButton>(R.id.setup_download).setOnClickListener { download() }
        updates = ModelUpdatesCard(this, view, ::start, ::reload)
        selection = SetupSelection(view, ::open)
        bindSwitch(view, R.id.pre_read_row, R.string.set_pre_read, R.string.set_pre_read_summary, Prefs.preRead) { Prefs.put("pre_read", it) }
        bindSwitch(view, R.id.native_row, R.string.set_native_results, R.string.set_native_results_summary, Prefs.nativeResults) { Prefs.put("google_native", it) }
        markNews(view)
    }

    override fun onDestroyView() { super.onDestroyView(); updates = null; selection = null }

    private fun open(page: Fragment) { (activity as? SettingsActivity)?.open(page) }

    /** The label and the edge that mark what is new here. */
    private fun markNews(view: View) {
        for ((card, label) in listOf(R.id.object_card to R.id.object_new, R.id.after_card to R.id.after_new, R.id.overlay_card to R.id.overlay_new)) {
            view.findViewById<View>(label).visibility = if (news) View.VISIBLE else View.GONE
            view.findViewById<MaterialCardView>(card).run {
                strokeColor = themeColor(androidx.appcompat.R.attr.colorPrimary)
                strokeWidth = if (news) dp(2) else 0
            }
        }
    }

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
        selection?.show()
        reload() // back from the system settings or a models page: either may have changed
    }

    override fun onPause() {
        super.onPause()
        Models.listeners -= listener
        view?.removeCallbacks(recheck)
        rechecked = false
    }

    private fun showService() {
        val root = view ?: return
        val status = ServiceStatus.of(requireContext())
        root.findViewById<TextView>(R.id.service_title).run {
            // Without text recognition it opens, but is not ready for much.
            val ready = status.ready && ocrReady
            setText(when { status.stopped -> R.string.set_a11y_stopped; ready -> R.string.set_ready; else -> R.string.set_setup_service })
            setCompoundDrawablesRelativeWithIntrinsicBounds(if (ready) R.drawable.ic_check else R.drawable.ic_touch, 0, 0, 0)
        }
        root.findViewById<TextView>(R.id.service_state).text = status.text(requireContext())
        // Opening the app may restart a stopped service; look once more when it had the time.
        if (status.stopped && !rechecked) { rechecked = true; root.postDelayed(recheck, ServiceStatus.RECHECK_MS) }
    }

    /** The install state is disk work: read it on the IO pool, then rebuild the rows. */
    private fun reload() {
        val my = ++loadGen
        val c = requireContext().applicationContext
        App.io.execute {
            val ids = Models.snapshotBlocking().installed
            val items = ModelUpdates.find()
            val found = SetupOffer.find(c, ids)
            val ready = LocalOcr.ready
            App.ui { if (isAdded && view != null && my == loadGen) { ocrReady = ready; showService(); build(ids, items, found) } }
        }
    }

    private fun build(ids: Set<String>, items: List<ModelUpdates.Item>, found: List<SetupOffer>) {
        installed = ids
        offers = found
        // Events are missed while the page is paused: a download that ended meanwhile is let go,
        // and one still running (the page was left and opened again) is followed again.
        batch.running.filterNot(Models::running).forEach(batch::finished)
        for (id in wanted() + items.flatMap { it.ids }) if (id !in batch && Models.running(id)) batch.start(id, bytes(id))

        val root = view ?: return
        val quesel = Prefs.ocrEngine == OcrEngine.QUESEL_OCR
        val target = Prefs.targetLang
        root.findViewById<TextView>(R.id.ocr_detail).text = if (quesel) getString(R.string.set_setup_text_detail_quesel_ocr)
            else getString(R.string.set_setup_text_detail, size(downloadSize(listOf(LocalOcr.detector))))
        root.findViewById<TextView>(R.id.mt_detail).text = when {
            !BergamotModel.available -> getString(R.string.set_not_available_cpu, Models.abi ?: getString(R.string.set_unknown))
            target != "en" -> getString(R.string.set_setup_translation_detail, Locale.forLanguageTag(target).displayLanguage)
            offers.any { it.group == SetupOffer.Group.TRANSLATION } -> getString(R.string.set_setup_translation_others)
            else -> getString(R.string.set_setup_translation_none)
        }
        updates?.show(items)
        rows()
    }

    private fun rows() {
        val root = view ?: return
        fill(root.findViewById(R.id.ocr_list), offers.filter { it.group == SetupOffer.Group.TEXT && (it.main || everyScript) })
        fill(root.findViewById(R.id.mt_list), offers.filter { it.group == SetupOffer.Group.TRANSLATION })
        fill(root.findViewById(R.id.extra_list), offers.filter { it.group == SetupOffer.Group.OBJECTS })
        showProgress()
    }

    /** The way to the whole list, with how many scripts are ticked in it. */
    private fun scripts(root: View) {
        val scripts = offers.filter { it.part?.isScript == true }
        root.findViewById<MaterialButton>(R.id.ocr_more).run {
            visibility = if (scripts.isNotEmpty() && everyScript) View.GONE else View.VISIBLE
            text = if (scripts.isEmpty()) getString(R.string.set_setup_more_scripts)
                else getString(R.string.set_setup_choose_scripts, scripts.count(::checked), scripts.size)
        }
    }

    private fun fill(list: LinearLayout, items: List<SetupOffer>) {
        list.removeAllViews()
        for (o in items) {
            val row = layoutInflater.inflate(R.layout.item_setup_pack, list, false)
            val box = row.findViewById<MaterialCheckBox>(R.id.pack_check)
            row.findViewById<TextView>(R.id.pack_title).text = o.title
            row.findViewById<TextView>(R.id.pack_summary).text = when {
                o.id in installed -> getString(R.string.set_installed)
                Models.job(o.id) in failed && checked(o) -> getString(R.string.set_failed, failed[Models.job(o.id)])
                Models.job(o.id) in batch && checked(o) -> getString(R.string.set_downloading_one, size(o.size))
                else -> size(o.size)
            }
            box.isChecked = checked(o)
            // An installed pack is managed on the models pages; here it only shows as done.
            row.isEnabled = o.id !in installed; box.isEnabled = row.isEnabled
            row.setOnClickListener {
                choose(o, !checked(o))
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

    /** A script is read with the set's own models: ticking one brings them along, and without them none is left. */
    private fun choose(o: SetupOffer, on: Boolean) {
        choice[o.id] = on
        val others = when {
            o.part != null && on -> offers.filter { it.id == QueselOcr.MODEL_DIR }
            o.id == QueselOcr.MODEL_DIR && !on -> offers.filter { it.part != null }
            else -> return
        }
        for (other in others) choice[other.id] = on
        view?.post { rows() }
    }

    /** What the ticks still ask for: every download job with its bytes. */
    private fun missing(): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val ticked = offers.filter(::checked)
        // Classic's scripts share a detector.
        val scripts = ticked.mapNotNullTo(LinkedHashSet()) { it.script }
        if (scripts.isNotEmpty()) for (id in LocalOcr.packs(scripts)) if (id !in installed) out[id] = downloadSize(listOf(id))
        for (o in ticked) if (o.script == null && o.id !in installed) out.merge(Models.job(o.id), o.size, Long::plus)
        return out
    }

    private fun wanted() = missing().keys

    private fun bytes(id: String) = missing()[id] ?: downloadSize(listOf(id))

    private fun showProgress() {
        val root = view ?: return
        scripts(root)
        val state = root.findViewById<TextView>(R.id.download_state)
        val bar = root.findViewById<LinearProgressIndicator>(R.id.download_progress)
        val button = root.findViewById<MaterialButton>(R.id.setup_download)
        val running = batch.running.isNotEmpty()
        val missing = missing()
        val lastFailure = failed.entries.lastOrNull { it.key in missing }
        val block = if (running || missing.isEmpty()) null else DownloadBlock.now()
        bar.visibility = if (running) View.VISIBLE else View.GONE
        if (running) bar.setProgressCompat((batch.done * 1000 / batch.total.coerceAtLeast(1)).toInt(), true)
        state.text = when {
            running -> getString(R.string.set_setup_downloading, size(batch.done), size(batch.total))
            block != null -> getString(block.waiting)
            lastFailure != null -> getString(R.string.set_setup_failed, name(lastFailure.key), lastFailure.value)
            missing.isNotEmpty() -> ""
            offers.none(::checked) -> getString(R.string.set_setup_nothing)
            else -> getString(R.string.set_setup_all_installed)
        }
        state.visibility = if (state.text.isEmpty()) View.GONE else View.VISIBLE
        // With nothing left to fetch the button goes, and Done is the way on. While a setting
        // forbids downloads it leads to that setting.
        button.isEnabled = !running
        button.visibility = if (missing.isEmpty() && !running) View.GONE else View.VISIBLE
        button.setIconResource(if (block?.setting != null) R.drawable.ic_shield else R.drawable.ic_download)
        button.text = when {
            block?.setting != null -> getString(R.string.set_setup_review_network)
            missing.values.sum() > 0 -> getString(R.string.set_setup_download, size(missing.values.sum()))
            else -> getString(R.string.set_download)
        }
    }

    private fun name(id: String) = if (id == QueselOcr.MODEL_DIR) getString(R.string.set_quesel_ocr_model_title) else Models.pack(id)?.title ?: id

    private fun download() {
        DownloadBlock.now()?.let { block ->
            // It may have come up since the page was drawn; without a network there is nothing to open.
            if (block.setting == null) showProgress()
            else open(SettingsPage.NETWORK.fragment(getString(R.string.set_network_privacy), block.setting))
            return
        }
        val ticked = offers.filter(::checked)
        val missing = missing()
        // The ticked scripts become the ones OCR reads; with none ticked the setting stays as it was.
        val scripts = ticked.mapNotNull { it.script }
        if (scripts.isNotEmpty()) Prefs.put("ocr_scripts", scripts.map { it.id }.toSet())
        if (QueselOcr.MODEL_DIR in missing) QueselOcrDownload.want(ticked.mapNotNullTo(HashSet()) { it.part })
        start(missing.keys.toList())
    }

    private fun start(ids: List<String>) {
        failed.clear()
        for (id in ids) {
            batch.start(id, bytes(id))
            Models.download(id) // a pack already downloading is left to its running job
        }
        rows()
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(requireContext(), bytes)

    private companion object {
        const val STATE_ON = "setup_on"
        const val STATE_OFF = "setup_off"
        const val STATE_ALL = "setup_all_scripts"
        const val STATE_NEWS = "setup_news"
    }
}
