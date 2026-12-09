package org.quesel.ui

import android.Manifest
import android.app.role.RoleManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.Vault
import org.quesel.capture.SystemBubble
import org.quesel.capture.accessibilityOn
import org.quesel.history.HistoryStore
import org.quesel.net.Net
import org.xmlpull.v1.XmlPullParser

/** The launcher entry: settings only. All of Quesel's functionality lives in the overlay. */
class SettingsActivity : AppCompatActivity(), PreferenceFragmentCompat.OnPreferenceStartFragmentCallback {
    private lateinit var toolbar: MaterialToolbar
    private var searchItem: MenuItem? = null

    override fun attachBaseContext(newBase: android.content.Context) {
        Theming.prepare() // before the AppCompat delegate reads the day/night mode
        super.attachBaseContext(newBase)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_Quesel)
        Theming.apply(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.settings)
        if (org.quesel.BuildConfig.DEBUG && intent.getBooleanExtra("bench", false)) {
            // Debug builds only: adb shell am start -n <pkg>/org.quesel.ui.SettingsActivity --ez bench true [--es accel xnnpack] [--ei threads 4]
            intent.getStringExtra("accel")?.let { Prefs.put("accel", it) }
            if (intent.hasExtra("threads")) Prefs.put("threads", intent.getIntExtra("threads", 0).toString())
            org.quesel.ml.Runtime.unloadAll()
            org.quesel.App.bg.execute { android.util.Log.i("Quesel", "BENCH\n" + org.quesel.ml.Bench.run()) }
        }
        if (org.quesel.BuildConfig.DEBUG && intent.getBooleanExtra("sweep", false))
            org.quesel.App.bg.execute { android.util.Log.i("Quesel", "SWEEP\n" + org.quesel.ml.Bench.sweep()) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("ocr_dir")?.let { org.quesel.ml.OcrDir.run(this, it, intent.getIntExtra("repeat", 1), intent.getIntExtra("max_side", 1600)) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("download")?.split(',')?.forEach { org.quesel.ml.Models.download(it) }
        toolbar = findViewById(R.id.toolbar)
        setSupportActionBar(toolbar)
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { v, i ->
            val b = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(left = b.left, right = b.right, top = b.top); findViewById<android.view.View>(R.id.container).updatePadding(bottom = b.bottom); i
        }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.container, SectionFragment()).commit()
            openRequestedPage()
            showActivationMessage()
        }
        val up = { supportActionBar?.setDisplayHomeAsUpEnabled(supportFragmentManager.backStackEntryCount > 0) }
        supportFragmentManager.addOnBackStackChangedListener { up() }
        up() // also after a theme change recreated the activity
    }

    /** Opens the page named by an "open" extra (history, a tile with the service off, or a debug link). */
    private fun openRequestedPage() {
        when (intent.getStringExtra("open")) {
            "models" -> open(ModelsFragment())
            "activation" -> if (!showingSection("pref_activation")) open(SectionFragment().apply {
                arguments = bundleOf("xml" to "pref_activation", "title" to "Activation")
            })
            "history" -> open(SectionFragment().apply {
                arguments = bundleOf("xml" to "pref_history", "title" to "History")
            })
        }
    }

    private fun showingSection(xml: String) =
        (supportFragmentManager.findFragmentById(R.id.container) as? SectionFragment)?.arguments?.getString("xml") == xml

    /** Shows the tile's explanation once; a recreation or a second intent must not repeat it. */
    private fun showActivationMessage() {
        val message = intent.getStringExtra("activation_message") ?: return
        intent.removeExtra("activation_message")
        if (message !in org.quesel.capture.TileActions.MESSAGES) return
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openRequestedPage()
        showActivationMessage()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.settings, menu)
        val item = menu.findItem(R.id.search); searchItem = item
        (item.actionView as SearchView).apply {
            queryHint = "Search settings"
            maxWidth = Int.MAX_VALUE
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true.also { clearFocus() }
                override fun onQueryTextChange(q: String): Boolean { search(q); return true }
            })
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem) = true
            override fun onMenuItemActionCollapse(i: MenuItem) = true.also { search("") }
        })
        return true
    }

    private fun search(q: String) {
        val fm = supportFragmentManager
        val shown = fm.findFragmentByTag(SearchFragment.TAG) as? SearchFragment
        when {
            q.isBlank() -> if (shown != null) fm.popBackStack(SearchFragment.TAG, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            shown != null -> shown.update(q)
            else -> fm.beginTransaction().replace(R.id.container, SearchFragment().apply { arguments = bundleOf("q" to q) }, SearchFragment.TAG)
                .addToBackStack(SearchFragment.TAG).commit()
        }
    }

    /** Opens a settings page from a search result, scrolled to [focus]. */
    fun openFromSearch(f: Fragment) {
        searchItem?.collapseActionView() // pops the search results
        supportFragmentManager.executePendingTransactions()
        open(f)
    }

    private fun open(f: Fragment) {
        supportFragmentManager.beginTransaction().replace(R.id.container, f).addToBackStack(null).commit()
    }

    override fun onSupportNavigateUp(): Boolean { onBackPressedDispatcher.onBackPressed(); return true }

    override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
        val f: Fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, pref.fragment!!)
        f.arguments = Bundle(pref.extras).apply { putString("title", pref.title?.toString()) }
        open(f)
        return true
    }
}

/**
 * Preference screens with Material 3 dialogs: the androidx.preference dialogs are AppCompat
 * ones, so list, multi-choice and text settings are shown with MaterialAlertDialogBuilder here.
 */
abstract class M3PreferenceFragment : PreferenceFragmentCompat() {
    companion object {
        val COLOR_KEYS = setOf("theme_custom", "theme_bg_custom", "capture_c1", "capture_c2", "capture_c3") +
            Theming.FILTER_COLORS.values.map { it.first }
        /** Edited in a multi-line dialog: one URL or one host per line. */
        val MULTILINE_KEYS = setOf("web_block_urls", "web_block_extra")
    }

    open val pageTitle: String? get() = arguments?.getString("title")

    override fun onResume() {
        super.onResume()
        activity?.title = pageTitle ?: getString(R.string.app_name)
    }

    override fun onDisplayPreferenceDialog(p: Preference) {
        val ctx = requireContext()
        when (p) {
            is ListPreference -> MaterialAlertDialogBuilder(ctx).setTitle(p.title)
                .setSingleChoiceItems(p.entries, p.findIndexOfValue(p.value)) { d, w ->
                    val v = p.entryValues[w].toString()
                    if (p.callChangeListener(v)) p.value = v
                    d.dismiss()
                }.setNegativeButton(android.R.string.cancel, null).show()
            is MultiSelectListPreference -> {
                val values = p.entryValues.map { it.toString() }
                val checked = BooleanArray(values.size) { values[it] in p.values }
                MaterialAlertDialogBuilder(ctx).setTitle(p.title)
                    .setMultiChoiceItems(p.entries, checked) { _, w, c -> checked[w] = c }
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val set = values.filterIndexed { i, _ -> checked[i] }.toSet()
                        if (p.callChangeListener(set)) p.values = set
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
            is EditTextPreference if p.key in COLOR_KEYS -> ColorPicker.show(ctx, p.title, p.text) { hex ->
                if (p.callChangeListener(hex)) p.text = hex
            }
            is EditTextPreference -> {
                val secret = p.key.startsWith("secret_")
                val multiline = p.key in MULTILINE_KEYS
                val layout = TextInputLayout(ctx).apply {
                    if (secret) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
                    else endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
                }
                val field = TextInputEditText(layout.context).apply {
                    setText(if (secret) "" else p.text)
                    inputType = when {
                        secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                        multiline -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_VARIATION_URI
                        else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                    }
                    isSingleLine = !multiline
                    if (multiline) { minLines = 6; gravity = android.view.Gravity.TOP or android.view.Gravity.START }
                    if (secret) hint = "Paste the key"
                }
                layout.addView(field)
                val pad = (24 * resources.displayMetrics.density).toInt()
                val box = FrameLayout(ctx).apply { setPadding(pad, pad / 3, pad, 0); addView(layout) }
                val d = MaterialAlertDialogBuilder(ctx).setTitle(p.title).setMessage(p.dialogMessage).setView(box)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val v = field.text.toString().trim()
                        if (p.callChangeListener(v)) p.text = v
                    }.setNegativeButton(android.R.string.cancel, null).create()
                d.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
                d.show(); field.requestFocus(); field.setSelection(field.text?.length ?: 0)
            }
            else -> super.onDisplayPreferenceDialog(p)
        }
    }
}

/** One settings page, from the XML resource named in the "xml" argument (default: the start page). */
/** Settings exports are a few kilobytes: anything this large is not one. */
private const val MAX_IMPORT = 1 shl 20

class SectionFragment : M3PreferenceFragment(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val xml get() = arguments?.getString("xml") ?: "settings_root"
    private var pickingAccent = false
    private val xmlRes get() = resources.getIdentifier(xml, "xml", requireContext().packageName)

    private val exporter = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@registerForActivityResult
        runCatching { requireContext().contentResolver.openOutputStream(uri)!!.use { it.write(Prefs.exportJson().toByteArray()) } }
            .onSuccess { toast("Settings exported") }.onFailure { toast("Export failed: ${it.message}") }
    }
    private val importer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@registerForActivityResult
        val resolver = requireContext().contentResolver
        // Read and parse off the UI thread, and refuse files far larger than any settings export.
        org.quesel.App.io.execute {
            val read = runCatching {
                val raw = resolver.openInputStream(uri)!!.use { s ->
                    val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(8192); var n = 0
                    while (s.read(buf).also { n = it } >= 0) { out.write(buf, 0, n); require(out.size() <= MAX_IMPORT) { "the file is too large" } }
                    out.toString(Charsets.UTF_8.name())
                }
                raw to org.quesel.SettingsFile.importChanges(raw)
            }
            org.quesel.App.ui { if (isAdded) read.fold({ (raw, changes) -> confirmImport(raw, changes) }, { toast("Import failed: ${it.message}") }) }
        }
    }

    /**
     * The Android 13+ notification permission; asked only when the Android bubble style is picked.
     * A refusal keeps the overlay bubble.
     */
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!isAdded) return@registerForActivityResult
        Prefs.put("bubble_style", if (granted) SystemBubble.STYLE else "overlay")
        if (!granted) toast("Notifications are off, so Quesel keeps its overlay bubble.")
    }

    private fun confirmImport(raw: String, changes: Map<String, String>) {
        fun apply(withSensitive: Boolean) = runCatching { org.quesel.SettingsFile.importJson(raw, withSensitive) }
            .onSuccess { n -> toast("Imported $n settings"); requireActivity().recreate() }
            .onFailure { toast("Import failed: ${it.message}") }
        // Settings that decide where data is sent are applied only after the user has seen them:
        // a shared file could otherwise send selections, or the stored API keys, to its author.
        if (changes.isEmpty()) { apply(false); return }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle("Network settings in this file")
            .setMessage("These settings decide where your selections, text and API keys are sent. Apply them only if " +
                "you made this file yourself:\n\n" + changes.entries.joinToString("\n") { "• ${it.key}: ${it.value.ifEmpty { "(empty)" }}" })
            .setPositiveButton("Apply all") { _, _ -> apply(true) }
            .setNegativeButton("Skip these") { _, _ -> apply(false) }
            .setNeutralButton("Cancel", null)
            .show()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(xmlRes, rootKey)
        setup()
        arguments?.getString("focus")?.let { k -> findPreference<Preference>(k)?.let { scrollToPreference(it) } }
    }

    private fun toast(s: String) = Toast.makeText(requireContext(), s, Toast.LENGTH_SHORT).show()

    /** Cached host counts of the user's lists, for the "Update lists" summary. */
    private fun blocklistSummary(): String {
        val lists = Blocklist.cached()
        val parts = buildList {
            if (lists.isNotEmpty()) add("${lists.size} list${if (lists.size == 1) "" else "s"}, ${lists.sumOf { it.hosts }} hosts")
        }
        return if (parts.isEmpty()) "No lists downloaded yet" else parts.joinToString(" · ") + " cached"
    }

    /** Opens the colour picker for [key] right after "Custom" was chosen; [apply] runs when it closes. */
    private fun pickNow(key: String, apply: () -> Unit) {
        val p = findPreference<EditTextPreference>(key) ?: return
        pickingAccent = true // re-theme once the picker closes, not under it
        ColorPicker.show(requireContext(), p.title, p.text, onDismiss = { pickingAccent = false; apply() }) { hex -> p.text = hex }
    }

    /** Shows only the settings that apply to the current choices. */
    private fun visibility() {
        findPreference<Preference>("theme_custom")?.isVisible = Prefs.themeColor == "custom"
        val f = Prefs.captureFilter
        findPreference<Preference>("capture_palette")?.isVisible = f == "glow"
        listOf("capture_c1", "capture_c2", "capture_c3").forEach { findPreference<Preference>(it)?.isVisible = f == "glow" && Prefs.capturePalette == "custom" }
        for ((kind, kd) in Theming.FILTER_COLORS) findPreference<Preference>(kd.first)?.isVisible = f == kind
        findPreference<Preference>("theme_bg_custom")?.isVisible = Prefs.themeBackground == "custom"
        findPreference<Preference>("theme_mode")?.isEnabled = Prefs.themeBackground != "custom"
        findPreference<Preference>("theme_black")?.isEnabled = Prefs.themeBackground != "custom"
        listOf("capture_strength", "capture_grain").forEach { findPreference<Preference>(it)?.isVisible = f != "none" }
    }

    override fun onSharedPreferenceChanged(sp: SharedPreferences?, key: String?) {
        visibility()
        when (key) {
            "theme_mode" -> AppCompatDelegate.setDefaultNightMode(Theming.nightMode())
            "theme_color", "theme_custom" -> if (!pickingAccent) activity?.recreate()
            "theme_black" -> activity?.recreate()
            "theme_background", "theme_bg_custom" -> if (!pickingAccent) {
                val mode = Theming.nightMode()
                if (mode != AppCompatDelegate.getDefaultNightMode()) AppCompatDelegate.setDefaultNightMode(mode) else activity?.recreate()
            }
            "bubble_style" -> { refresh(); if (Prefs.bubbleOn) SystemBubble.show(requireContext()) }
        }
    }

    override fun onStart() { super.onStart(); Prefs.sp.registerOnSharedPreferenceChangeListener(this) }
    override fun onStop() { Prefs.sp.unregisterOnSharedPreferenceChangeListener(this); super.onStop() }

    private fun setup() {
        findPreference<Preference>("bubble_system_settings")?.isVisible = false
        findPreference<ListPreference>("bubble_style")?.setOnPreferenceChangeListener { _, v ->
            if (v != SystemBubble.STYLE || Build.VERSION.SDK_INT < 33 ||
                requireContext().checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) true
            else { notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS); false }
        }
        findPreference<EditTextPreference>("web_block_urls")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
            val n = p.text?.lineSequence()?.count { it.trim().let { l -> l.isNotEmpty() && !l.startsWith("#") } } ?: 0
            if (n == 0) "None" else "$n list${if (n == 1) "" else "s"}"
        }
        findPreference<EditTextPreference>("web_block_extra")?.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
            val n = org.quesel.core.net.BlocklistParser.parse(p.text.orEmpty()).size
            if (n == 0) "None" else "$n host${if (n == 1) "" else "s"}"
        }
        findPreference<Preference>("web_block_update")?.setOnPreferenceClickListener { p ->
            if (Prefs.blocklistUrls.isEmpty()) { toast("Add a blocklist URL or a preset list first"); return@setOnPreferenceClickListener true }
            if (!Net.allowed(Net.MODELS)) { toast("Downloads are blocked on this network (Settings → Network → Model downloads)"); return@setOnPreferenceClickListener true }
            p.summary = "Downloading…"
            App.bg.execute {
                val r = runCatching { Blocklist.update() }
                App.ui {
                    if (!isAdded) return@ui
                    p.summary = blocklistSummary()
                    r.onSuccess { infos ->
                        val message = if (infos.isEmpty()) "No lists to download."
                        else infos.joinToString("\n") { "${it.url}\n  ${it.hosts} hosts" } + "\n\nTotal: ${infos.sumOf { it.hosts }} hosts"
                        MaterialAlertDialogBuilder(requireContext()).setTitle("Blocklists updated").setMessage(message)
                            .setPositiveButton("OK", null).show()
                    }.onFailure { toast("Update failed: ${it.message}") }
                }
            }
            true
        }
        findPreference<ListPreference>("target_lang")?.let { if (it.value == null) it.value = Prefs.targetLang }
        for (k in listOf("secret_deepl_key", "secret_libre_key", "secret_google_key", "secret_ms_key")) findPreference<EditTextPreference>(k)?.apply {
            val name = k.removePrefix("secret_")
            summaryProvider = Preference.SummaryProvider<EditTextPreference> {
                if (Vault.has(requireContext(), name)) "Stored encrypted with an Android Keystore key" else "Not set"
            }
            setOnPreferenceChangeListener { p, v ->
                Vault.put(requireContext(), name, v as String)
                // force summary refresh; the plaintext is never written to preferences
                p.summaryProvider = p.summaryProvider; false
            }
        }
        // The stored key is for the server it was entered for: a different server needs it again.
        findPreference<EditTextPreference>("libre_url")?.setOnPreferenceChangeListener { _, v ->
            if (Vault.has(requireContext(), "libre_key") && !org.quesel.AiEndpoints.sameServer(Prefs.libreUrl, (v as String).trimEnd('/'))) {
                Vault.put(requireContext(), "libre_key", null)
                findPreference<EditTextPreference>("secret_libre_key")?.let { it.summaryProvider = it.summaryProvider }
                toast("The API key was removed: enter it again for this server")
            }
            true
        }
        listOf("text_custom_url", "searx_url", "image_custom_url", "libre_url").forEach { k ->
            findPreference<EditTextPreference>(k)?.let { p ->
                val base = p.summary
                p.summaryProvider = Preference.SummaryProvider<EditTextPreference> { it.text?.takeIf { t -> t.isNotBlank() } ?: base }
            }
        }
        COLOR_KEYS.forEach { k ->
            findPreference<EditTextPreference>(k)?.let { p ->
                fun swatch(hex: String?) {
                    val c = Theming.parseColor(hex) ?: return
                    val s = (24 * resources.displayMetrics.density).toInt()
                    p.icon = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c); setSize(s, s)
                        setStroke(s / 12, com.google.android.material.color.MaterialColors.getColor(requireContext(), com.google.android.material.R.attr.colorOutline, 0x80808080.toInt()))
                    }
                }
                p.isIconSpaceReserved = true
                swatch(p.text)
                p.setOnPreferenceChangeListener { _, v ->
                    (Theming.parseColor(v as String) != null).also { ok -> if (ok) swatch(v) }
                }
            }
        }
        findPreference<Preference>("assistant")?.setOnPreferenceClickListener {
            runCatching { startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
            true
        }
        findPreference<Preference>("web_clear")?.setOnPreferenceClickListener {
            // A short-lived WebView only to reach the shared HTTP cache.
            val v = runCatching { android.webkit.WebView(requireContext()) }.getOrNull()
            Web.clearData(v); v?.destroy(); toast("Cleared"); true }
        findPreference<Preference>("history")?.setOnPreferenceClickListener {
            startActivity(Intent(requireContext(), HistoryActivity::class.java)); true
        }
        findPreference<SwitchPreferenceCompat>("history_on")?.setOnPreferenceChangeListener { _, v ->
            if (v == false) HistoryStore.count { n ->
                if (n > 0 && isAdded) MaterialAlertDialogBuilder(requireContext()).setTitle("Turn off history?")
                    .setMessage("Delete the history entries that are already saved?")
                    .setPositiveButton("Delete") { _, _ -> HistoryStore.clear { ok -> if (!ok) toast("Could not clear the history") } }
                    .setNegativeButton("Keep", null).show()
            }
            true
        }
        findPreference<ListPreference>("history_days")?.setOnPreferenceChangeListener { _, _ ->
            HistoryStore.prune(); true
        }
        findPreference<Preference>("history_clear")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle("Clear search history?")
                .setMessage("All entries and thumbnails are deleted. This cannot be undone.")
                .setPositiveButton("Clear") { _, _ -> HistoryStore.clear { ok -> toast(if (ok) "History cleared" else "Could not clear the history") } }
                .setNegativeButton("Cancel", null).show(); true
        }
        findPreference<Preference>("export")?.setOnPreferenceClickListener { exporter.launch("quesel-settings.json"); true }
        findPreference<Preference>("import")?.setOnPreferenceClickListener { importer.launch(arrayOf("application/json", "text/*")); true }
        findPreference<Preference>("reset")?.setOnPreferenceClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle("Reset all settings?")
                .setMessage("API keys and downloaded models are kept.")
                .setPositiveButton("Reset") { _, _ ->
                    Prefs.sp.edit().clear().apply()
                    AppCompatDelegate.setDefaultNightMode(Theming.nightMode()); requireActivity().recreate()
                }
                .setNegativeButton("Cancel", null).show(); true
        }
        findPreference<Preference>("traffic")?.setOnPreferenceClickListener {
            Prefs.sp.edit().remove("stat_sent").remove("stat_received").apply(); refresh(); true
        }
        findPreference<Preference>("about")?.let { it.summary = "${it.summary}\nVersion ${org.quesel.BuildConfig.VERSION_NAME}" }
        // Picking "Custom" as accent opens the colour picker right away.
        findPreference<ListPreference>("theme_color")?.setOnPreferenceChangeListener { _, v ->
            if (v == "custom") pickNow("theme_custom") { activity?.recreate() }
            true
        }
        findPreference<ListPreference>("theme_mode")?.summaryProvider = Preference.SummaryProvider<ListPreference> {
            if (Prefs.themeBackground == "custom") "Follows the background colour" else it.entry
        }
        findPreference<ListPreference>("theme_background")?.setOnPreferenceChangeListener { _, v ->
            if (v == "custom") pickNow("theme_bg_custom") {
                val mode = Theming.nightMode()
                if (mode != AppCompatDelegate.getDefaultNightMode()) AppCompatDelegate.setDefaultNightMode(mode) else activity?.recreate()
            }
            true
        }
        visibility()
    }

    override fun onResume() { super.onResume(); refresh(); triggerList() }

    /** Activation: one entry per screen-edge trigger, each opening [TriggerFragment]. */
    private fun triggerList() {
        val cat = findPreference<PreferenceCategory>("trigger_list") ?: return
        org.quesel.capture.Triggers.migrate()
        for (i in cat.preferenceCount - 1 downTo 0) cat.getPreference(i).takeIf { it.key != "trigger_add" }?.let { cat.removePreference(it) }
        org.quesel.capture.Triggers.all.forEachIndexed { n, t ->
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
                val edges = arrayOf("Bottom", "Top", "Left", "Right")
                MaterialAlertDialogBuilder(requireContext()).setTitle("New trigger on which edge?")
                    .setItems(edges) { _, w -> org.quesel.capture.Triggers.add(edges[w].lowercase()); triggerList() }.show()
                true
            }
        }
    }

    private fun a11yEnabled(): Boolean = accessibilityOn(requireContext())

    private fun refresh() {
        Net.persistCounters()
        val c = requireContext()
        findPreference<Preference>("traffic")?.summary = "Sent ${Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_sent", 0))}, " +
            "received ${Formatter.formatShortFileSize(c, Prefs.sp.getLong("stat_received", 0))} (incl. model downloads). Tap to reset."
        findPreference<Preference>("status")?.apply {
            val assistant = c.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
            val on = a11yEnabled()
            title = if (on || assistant) "Ready" else "Turn on Quesel"
            summary = buildString {
                append(if (on) "Accessibility service on: long-press the bottom edge." else "Tap to enable the Quesel accessibility service (bottom-edge trigger).")
                if (assistant) append("\nSet as digital assistant: use your assistant gesture.")
            }
            setOnPreferenceClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
            }
        }
        findPreference<Preference>("edge_excluded")?.summary =
            Prefs.excludedApps.size.let { if (it == 0) "None" else "$it app${if (it == 1) "" else "s"}" }
        // Model stamps (a dozen file reads) and blocklist host counts are disk work: off the UI thread.
        App.bg.execute {
            val packs = org.quesel.ml.Models.installedPacks().size
            val used = org.quesel.ml.Models.usedBytes()
            val lists = blocklistSummary()
            App.ui {
                if (!isAdded) return@ui
                findPreference<Preference>("models")?.summary = "$packs packs installed · " +
                    Formatter.formatShortFileSize(c, used) + " used. Text recognition scripts and translation models."
                findPreference<Preference>("web_block_update")?.summary = lists
            }
        }
        val style = Prefs.bubbleStyle
        findPreference<ListPreference>("bubble_style")?.value = style // its summary is the simple provider from the XML
        findPreference<Preference>("bubble_system_settings")?.apply {
            isVisible = style == SystemBubble.STYLE
            if (isVisible) {
                summary = SystemBubble.status(c)
                setOnPreferenceClickListener { SystemBubble.openSettings(c); true }
            }
        }
    }
}

/** Search across every settings page: titles, summaries and section names. */
/** The settings of one screen-edge trigger ([org.quesel.capture.Trigger]), built in code. */
class TriggerFragment : M3PreferenceFragment() {
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        val t = org.quesel.capture.Trigger(arguments?.getString("id") ?: "1")
        val screen = preferenceManager.createPreferenceScreen(ctx)
        preferenceScreen = screen
        fun <P : Preference> P.add(key: String, title: String, default: Any?, summary: String? = null): P {
            this.key = t.key(key); this.title = title; isIconSpaceReserved = false
            summary?.let { this.summary = it }; setDefaultValue(default); screen.addPreference(this); return this
        }
        fun list(key: String, title: String, default: String, names: Array<String>, values: Array<String>) =
            ListPreference(ctx).apply { entries = names; entryValues = values; summaryProvider = ListPreference.SimpleSummaryProvider.getInstance() }
                .add(key, title, default)
        SwitchPreferenceCompat(ctx).add("enabled", "On", true)
        list("edge", "Edge", "bottom", arrayOf("Bottom", "Top", "Left", "Right"), arrayOf("bottom", "top", "left", "right"))
        list("gesture", "Gesture", "hold", arrayOf("Long press", "Double tap", "Swipe in from the edge"), arrayOf("hold", "double", "swipe"))
        list("mode", "Open in", "default", arrayOf("The overlay's start mode", "Select (circle to search)", "Select text", "Translate screen"),
            arrayOf("default", "select", "text", "translate"))
        SliderPreference(ctx, 10, 100, 1, "%").add("length", "Length (of the edge)", 45)
        SliderPreference(ctx, 8, 64, 1, "dp").add("thickness", "Thickness", 20)
        SliderPreference(ctx, -50, 50, 1, "%").add("offset", "Offset from the centre (of the edge)", 0)
        val hold = SliderPreference(ctx, 150, 1500, 50, "ms").add("hold", "Hold duration", 450)
        val open = list("open", "Open the overlay", "hold", resources.getStringArray(R.array.edge_open_names), resources.getStringArray(R.array.edge_open_values))
        SwitchPreferenceCompat(ctx).add("visible", "Show the strip", true, "A faint pill; off = invisible but still active")
        SwitchPreferenceCompat(ctx).add("passthrough", "Pass short taps through", true,
            "Taps on the strip reach the app underneath (with a double tap trigger, after a short wait)")
        SwitchPreferenceCompat(ctx).add("haptic", "Haptic feedback", true)
        screen.addPreference(Preference(ctx).apply {
            title = "Remove this trigger"; isIconSpaceReserved = false
            setOnPreferenceClickListener {
                org.quesel.capture.Triggers.remove(t.id); parentFragmentManager.popBackStack(); true
            }
        })
        fun sync(g: String) { hold.isVisible = g == "hold"; open.isVisible = g == "hold" }
        sync(t.gesture)
        findPreference<ListPreference>(t.key("gesture"))?.setOnPreferenceChangeListener { _, v -> sync(v as String); true }
    }
}

class SearchFragment : M3PreferenceFragment() {
    override val pageTitle get() = "Search settings"

    private class Entry(val xml: String?, val section: String, val key: String?, val title: String, val summary: String, val group: String = "")

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        update(arguments?.getString("q").orEmpty())
    }

    fun update(q: String) {
        arguments = bundleOf("q" to q)
        val screen = preferenceScreen ?: return
        screen.removeAll()
        val words = q.lowercase().split(' ').filter { it.isNotBlank() }
        val hits = index(requireContext()).filter { e ->
            val hay = "${e.title} ${e.summary} ${e.section} ${e.group}".lowercase()
            words.all { it in hay }
        }
        for (e in hits) screen.addPreference(Preference(requireContext()).apply {
            isIconSpaceReserved = false
            title = e.title
            summary = e.section + (if (e.group.isNotBlank() && e.group != e.section) " › " + e.group else "") +
                (if (e.summary.isNotBlank()) " · " + e.summary else "")
            setOnPreferenceClickListener {
                val f = if (e.xml == null) ModelsFragment()
                    else SectionFragment().apply { arguments = bundleOf("xml" to e.xml, "title" to e.section, "focus" to e.key) }
                (activity as SettingsActivity).openFromSearch(f); true
            }
        })
        if (hits.isEmpty()) screen.addPreference(Preference(requireContext()).apply {
            isIconSpaceReserved = false; isSelectable = false; title = "No settings match “$q”"
        })
    }

    companion object {
        const val TAG = "search"
        private var cache: List<Entry>? = null

        /** Reads the pages' XML once: the same titles and summaries the pages show. */
        private fun index(ctx: android.content.Context): List<Entry> = cache ?: buildList {
            val res = ctx.resources
            val root = res.getXml(R.xml.settings_root)
            var page: Triple<String, String, String>? = null // key, title, xml
            val pages = ArrayList<Triple<String?, String, String>>() // xml (null = models), title, summary
            fun attr(p: XmlPullParser, name: String): String? {
                for (i in 0 until p.attributeCount) if (p.getAttributeName(i) == name) {
                    val id = (p as android.content.res.XmlResourceParser).getAttributeResourceValue(i, 0)
                    return if (id != 0) res.getString(id) else p.getAttributeValue(i)
                }
                return null
            }
            while (root.next() != XmlPullParser.END_DOCUMENT) {
                if (root.eventType != XmlPullParser.START_TAG) continue
                when (root.name) {
                    "Preference" -> {
                        val t = attr(root, "title") ?: continue
                        page = Triple(attr(root, "key") ?: "", t, attr(root, "summary") ?: "")
                        if (attr(root, "fragment")?.endsWith("ModelsFragment") == true) pages += Triple(null, t, "Text recognition scripts, translation models, engine, threads")
                    }
                    "extra" -> if (attr(root, "name") == "xml") page?.let { pages += Triple(attr(root, "value")!!, it.second, it.third) }
                }
            }
            for ((xml, title, summary) in pages) {
                add(Entry(xml, title, null, title, summary))
                if (xml == null) continue
                val p = res.getXml(res.getIdentifier(xml, "xml", ctx.packageName))
                var group = ""
                while (p.next() != XmlPullParser.END_DOCUMENT) {
                    if (p.eventType != XmlPullParser.START_TAG || p.name == "PreferenceScreen") continue
                    if (p.name == "PreferenceCategory") { group = attr(p, "title") ?: ""; continue }
                    val t = attr(p, "title") ?: continue
                    add(Entry(xml, title, attr(p, "key"), t, attr(p, "summary") ?: "", group))
                }
            }
        }.also { cache = it }
    }
}
