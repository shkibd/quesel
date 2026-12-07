package org.quesel.ui

import android.os.Bundle
import android.text.format.Formatter
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SeekBarPreference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.quesel.App
import org.quesel.Prefs
import org.quesel.ml.Bench
import org.quesel.ml.LocalOcr
import org.quesel.ml.Models
import org.quesel.ml.Runtime
import org.quesel.net.Net

/**
 * The model settings, split into short pages: this top screen only summarises them and opens
 * [ModelsTextFragment], [ModelsTranslationFragment], [ModelsEngineFragment] and
 * [ModelsGeneralFragment]. Explicit, per-pack management as before: downloads start only from a
 * tap here or in the overlay.
 */
class ModelsFragment : M3PreferenceFragment() {
    override val pageTitle get() = "On-device models"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        App.bg.execute { Models.prune() }
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(entry("models_text", "Text recognition", ModelsTextFragment::class.java))
        screen.addPreference(entry("models_translation", "Translation languages", ModelsTranslationFragment::class.java))
        screen.addPreference(entry("models_engine", "Any language → English (Opus-MT)", ModelsEngineFragment::class.java))
        screen.addPreference(entry("models_general", "General", ModelsGeneralFragment::class.java))
    }

    private fun entry(key: String, title: String, cls: Class<*>): Preference =
        Preference(preferenceManager.context).apply {
            this.key = key; this.title = title; isIconSpaceReserved = false; isPersistent = false
            fragment = cls.name
        }

    override fun onResume() {
        super.onResume()
        val c = requireContext()
        val fmt: (Long) -> String = { Formatter.formatShortFileSize(c, it) }
        findPreference<Preference>("header")?.summary =
            "${Models.installedPacks().size + if (Models.runtimeInstalled) 1 else 0} installed · ${fmt(Models.usedBytes())} on device · " +
                "${Runtime.loadedCount} model(s) in memory now. Models load when used and are freed after the idle time."
        val ocr = Models.packs.filter { it.kind.startsWith("ocr") && Models.installed(it.id) }
        val speed = when (Prefs.ocrSpeed) { "fast" -> "Fast"; "accurate" -> "Accurate"; else -> "Balanced" }
        findPreference<Preference>("models_text")?.summary =
            "$speed · ${ocr.size} pack(s) installed · ${fmt(ocr.sumOf { it.size })}" +
                if (LocalOcr.missing().isEmpty()) "" else " · needs a download"
        val mt = Models.packs.filter { it.kind == "mt" && it.engine == "bergamot" }
        val mtIn = mt.filter { Models.installed(it.id) }
        findPreference<Preference>("models_translation")?.summary =
            "${mtIn.size} of ${mt.size} language pairs installed · ${fmt(mtIn.sumOf { it.size })}" +
                if (org.quesel.ml.BergamotModel.available) "" else " · not available on this CPU"
        val any = Models.pack("mt-mul-en")
        findPreference<Preference>("models_engine")?.summary =
            "ONNX Runtime ${Models.runtimeVersion}: ${if (Models.runtimeInstalled) "installed" else "not installed"} · " +
                "the multilingual model: ${if (any != null && Models.installed(any.id)) "installed" else "not installed"}"
        findPreference<Preference>("models_general")?.summary =
            "Threads: ${if (Prefs.threads == 0) "automatic" else Prefs.threads.toString()} · free model memory after ${Prefs.idleUnloadSec} s · benchmark"
    }
}

/** Shared per-pack list behaviour: one [Preference] per pack, progress, download and removal. */
abstract class ModelPackFragment : M3PreferenceFragment() {
    private val items = HashMap<String, Preference>()
    private val listener = Models.Listener { id, done, total, err ->
        val p = items[id] ?: return@Listener
        p.summary = when {
            err != null -> "Failed: $err"
            Models.running(id) && total > 0 -> "Downloading… ${done * 100 / total}% of ${fmt(total)}"
            Models.running(id) -> "Starting download…"
            else -> describe(id)
        }
        if (!Models.running(id)) onModelChanged()
    }

    protected fun fmt(b: Long) = Formatter.formatShortFileSize(requireContext(), b)

    protected fun describe(id: String): String {
        val size = if (id == Models.RUNTIME) Models.runtimeSize else Models.pack(id)?.size ?: 0
        return if (Models.installed(id)) "Installed · ${fmt(size)} · tap to remove"
        else "${fmt(if (id == Models.RUNTIME) Models.runtimeDownloadSize else size)} download · tap to get"
    }

    /** A pack row; [extra] is the pack's description, above the install state. */
    protected fun item(id: String, title: String, extra: String?): Preference {
        val p = Preference(preferenceManager.context).apply {
            key = "pack_$id"; this.title = title; isIconSpaceReserved = false; isPersistent = false
            summary = (extra?.let { "$it\n" } ?: "") + describe(id)
            setOnPreferenceClickListener { onTap(id, title); true }
        }
        items[id] = p
        return p
    }

    private fun onTap(id: String, title: String) {
        val ctx = requireContext()
        when {
            Models.running(id) -> MaterialAlertDialogBuilder(ctx).setTitle(title).setMessage("Cancel this download? Progress is kept and resumes later.")
                .setPositiveButton("Cancel download") { _, _ -> Models.cancel(id) }.setNegativeButton("Keep", null).show()
            Models.installed(id) -> MaterialAlertDialogBuilder(ctx).setTitle(title).setMessage("Remove it from this device?")
                .setPositiveButton("Remove") { _, _ -> Models.delete(id); items[id]?.summary = describe(id); onModelChanged() }
                .setNegativeButton("Cancel", null).show()
            else -> {
                val size = if (id == Models.RUNTIME) Models.runtimeDownloadSize else Models.pack(id)?.size ?: 0
                val blocked = !Net.allowed(Net.MODELS)
                MaterialAlertDialogBuilder(ctx).setTitle(title)
                    .setMessage("Download ${fmt(size)} now?" + if (blocked) "\n\nModel downloads are blocked on the current network (Settings → Network → Model downloads)." else "")
                    .setPositiveButton("Download") { _, _ -> Models.download(id) }.setNegativeButton("Cancel", null).show()
            }
        }
    }

    /** Called after a download or removal finished, and on every resume. */
    protected open fun onModelChanged() {}

    /** Adds a titled category to [screen] and fills it with [build]. */
    protected fun category(screen: androidx.preference.PreferenceScreen, title: String, build: PreferenceCategory.() -> Unit): PreferenceCategory =
        PreferenceCategory(preferenceManager.context).apply {
            this.title = title
            isIconSpaceReserved = false
            screen.addPreference(this)
        }.also { build.invoke(it) }

    override fun onResume() { super.onResume(); Models.listeners += listener; onModelChanged() }
    override fun onPause() { super.onPause(); Models.listeners -= listener }
}

class ModelsTextFragment : ModelPackFragment() {
    override val pageTitle get() = "Text recognition"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })

        category(screen, "Options") {
            addPreference(ListPreference(ctx).apply {
                key = "ocr_speed"; title = "Text recognition speed"; isIconSpaceReserved = false; setDefaultValue("balanced")
                entries = arrayOf("Fast", "Balanced", "Accurate"); entryValues = arrayOf("fast", "balanced", "accurate")
                summaryProvider = Preference.SummaryProvider<ListPreference> {
                    when (it.value) {
                        "fast" -> "PP-OCRv6 tiny detection and recognition: about 3× faster than Balanced, with about twice the errors (Japanese is not supported)."
                        "accurate" -> "PP-OCRv5 detection and the PP-OCRv6 small recognizer: the most accurate, 1.2–1.4× slower than Balanced."
                        else -> "PP-OCRv5 mobile detection and script recognizers: the default balance of speed and accuracy."
                    }
                }
                setOnPreferenceChangeListener { _, _ -> Runtime.unloadAll(); true }
            })
        }

        category(screen, "Scripts (PP-OCRv5)") {
            addPreference(MultiSelectListPreference(ctx).apply {
                key = "ocr_scripts"; title = "Scripts to recognize"; isIconSpaceReserved = false; setDefaultValue(setOf("latin"))
                val recs = Models.packs.filter { it.kind == "ocr-rec" }
                entries = recs.map { it.title }.toTypedArray(); entryValues = recs.map { it.script!! }.toTypedArray()
                summaryProvider = Preference.SummaryProvider<MultiSelectListPreference> { p ->
                    "Each enabled script needs its pack; the most confident reading per line wins. " +
                        recs.filter { it.script in p.values }.joinToString { it.script!! }
                }
            })
            Models.packs.filter { it.kind == "ocr-rec" }.forEach {
                addPreference(item(it.id, it.title, "PP-OCRv5 mobile (Apache-2.0)"))
            }
        }

        category(screen, "PP-OCRv6 speed models") {
            addPreference(item("ocr-det-v6-tiny", "Text detection (PP-OCRv6 tiny)", "Used by Fast mode"))
            addPreference(item("ocr-rec-v6-tiny", "PP-OCRv6 tiny: Latin and Chinese", "Used by Fast mode; the v5 script recognizers above still read the other scripts"))
            addPreference(item("ocr-rec-v6-small", "PP-OCRv6 small: Latin and Chinese", "Used by Accurate mode; covers Japanese too"))
        }

        category(screen, "Detection") {
            addPreference(item("ocr-det", "Text detection (PP-OCRv5 mobile)", "Used by Balanced and Accurate modes"))
        }
    }

    override fun onModelChanged() {
        val speed = when (Prefs.ocrSpeed) { "fast" -> "Fast"; "accurate" -> "Accurate"; else -> "Balanced" }
        findPreference<Preference>("header")?.summary = "Speed: $speed. " +
            if (LocalOcr.missing().isEmpty()) "Everything this mode needs is installed."
            else "Missing: ${LocalOcr.missing().joinToString { Models.pack(it)?.title ?: it }}."
    }
}

/** Firefox Translations packs: installed ones first, then the rest, with the total installed size. */
class ModelsTranslationFragment : ModelPackFragment() {
    override val pageTitle get() = "Translation languages"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        if (!org.quesel.ml.BergamotModel.available) screen.addPreference(Preference(ctx).apply {
            isIconSpaceReserved = false; isSelectable = false
            summary = "Not available for this phone's processor (${Models.abi ?: "unknown"})"
        })
        val packs = Models.packs.filter { it.kind == "mt" && it.engine == "bergamot" }.sortedBy { it.title.lowercase() }
        val installed = packs.filter { Models.installed(it.id) }
        val available = packs - installed.toSet()
        if (installed.isEmpty()) screen.addPreference(note("No Firefox Translations packs installed yet."))
        else category(screen, "Installed (${installed.size})") {
            installed.forEach { addPreference(item(it.id, it.title, null)) }
        }
        if (available.isNotEmpty()) category(screen, "Available (${available.size})") {
            available.forEach { addPreference(item(it.id, it.title, null)) }
        }
    }

    private fun note(text: String) = Preference(preferenceManager.context).apply {
        isIconSpaceReserved = false; isSelectable = false; summary = text
    }

    override fun onModelChanged() {
        val packs = Models.packs.filter { it.kind == "mt" && it.engine == "bergamot" }
        val installed = packs.filter { Models.installed(it.id) }
        findPreference<Preference>("header")?.summary =
            "${installed.size} of ${packs.size} language pairs installed · ${fmt(installed.sumOf { it.size })} " +
                "(Firefox Translations, MPL-2.0). Pairs to and from English; other pairs pivot through English."
    }
}

class ModelsEngineFragment : ModelPackFragment() {
    override val pageTitle get() = "Any language → English (Opus-MT)"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(item(Models.RUNTIME, "ONNX Runtime ${Models.runtimeVersion} (${Models.abi ?: "unsupported CPU"})",
            "Engine for the model below only (Firefox Translations and text recognition have their own, built in). Fetched from Maven Central and verified by SHA-256."))
        screen.addPreference(ListPreference(ctx).apply {
            key = "accel"; title = "Translation acceleration"; isIconSpaceReserved = false; setDefaultValue("cpu")
            entries = arrayOf("CPU (default)", "XNNPACK (optimized CPU kernels)", "NNAPI (NPU/GPU where supported)")
            entryValues = arrayOf("cpu", "xnnpack", "nnapi"); summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAll(); true }
        })
        Models.packs.filter { it.kind == "mt" && it.engine != "bergamot" }.forEach {
            screen.addPreference(item(it.id, it.title, "Slower and larger; for languages without a Firefox Translations model"))
        }
    }

    override fun onModelChanged() {
        val any = Models.pack("mt-mul-en")
        findPreference<Preference>("header")?.summary =
            "ONNX Runtime: ${if (Models.runtimeInstalled) "installed" else "not installed"} · " +
                "the multilingual model: ${if (any != null && Models.installed(any.id)) "installed (${fmt(any.size)})" else "not installed"}. " +
                "Needed only for languages without a Firefox Translations model."
    }
}

class ModelsGeneralFragment : ModelPackFragment() {
    override val pageTitle get() = "General"

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = preferenceManager.context
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        screen.addPreference(Preference(ctx).apply { key = "header"; isIconSpaceReserved = false; isSelectable = false })
        screen.addPreference(ListPreference(ctx).apply {
            key = "threads"; title = "Threads"; isIconSpaceReserved = false; setDefaultValue("0")
            entries = arrayOf("Automatic", "1 (lowest power)", "2", "4"); entryValues = arrayOf("0", "1", "2", "4")
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, _ -> Runtime.unloadAll(); true }
        })
        screen.addPreference(SeekBarPreference(ctx).apply {
            key = "idle_unload"; title = "Free model memory after idle (s)"; isIconSpaceReserved = false
            min = 5; max = 600; seekBarIncrement = 5; showSeekBarValue = true; setDefaultValue(60)
        })
        screen.addPreference(Preference(ctx).apply {
            title = "Benchmark"; summary = "Measures on-device latency and memory with synthetic content"; isIconSpaceReserved = false
            setOnPreferenceClickListener { p -> p.summary = "Running…"; App.bg.execute { val r = Bench.run(); App.ui { if (isAdded) p.summary = r } }; true }
        })
        category(screen, "Object selection (PP-PicoDet, Apache-2.0)") {
            Models.packs.filter { it.kind == "vision" }.forEach { addPreference(item(it.id, it.title,
                "The object under a tap in the overlay; the fixed square is used when nothing is found")) }
        }
    }

    override fun onModelChanged() {
        findPreference<Preference>("header")?.summary =
            "${Models.installedPacks().size + if (Models.runtimeInstalled) 1 else 0} packs installed · ${fmt(Models.usedBytes())} on device · " +
                "${Runtime.loadedCount} model(s) in memory now. Text recognition and translation settings are on their own pages."
    }
}
