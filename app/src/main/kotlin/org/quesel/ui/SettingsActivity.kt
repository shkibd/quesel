package org.quesel.ui

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.snackbar.Snackbar
import org.quesel.R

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
            intent.getStringExtra("accel")?.let { a -> org.quesel.core.settings.Accel.of(a)?.let { org.quesel.Prefs.put("accel", it.wire) } }
            if (intent.hasExtra("threads")) org.quesel.Prefs.put("threads", intent.getIntExtra("threads", 0).toString())
            org.quesel.ml.Runtime.unloadAll()
            org.quesel.App.bg.execute { android.util.Log.i("Quesel", "BENCH\n" + org.quesel.ml.Bench.run()) }
        }
        if (org.quesel.BuildConfig.DEBUG && intent.getBooleanExtra("sweep", false))
            org.quesel.App.bg.execute { android.util.Log.i("Quesel", "SWEEP\n" + org.quesel.ml.Bench.sweep()) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("ocr_dir")?.let { org.quesel.ml.OcrDir.run(this, it, intent.getIntExtra("repeat", 1), intent.getIntExtra("max_side", 1600)) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("quesel_ocr_dir")?.let { org.quesel.ml.QueselOcrProbe.run(this, it, intent.getStringExtra("quesel_ocr_profile") ?: "best", intent.getIntExtra("repeat", 1)) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("quesel_ocr_import")?.let { org.quesel.ml.QueselOcrImport.run(this, it) }
        if (org.quesel.BuildConfig.TEST_HOOKS) intent.getStringExtra("ocr_ab_dir")?.let {
            org.quesel.ml.OcrAbProbe.run(this, it, intent.getStringExtra("ocr_ab_engine") ?: "classic",
                intent.getStringExtra("ocr_ab_speed") ?: "balanced", intent.getStringExtra("scripts"),
                intent.getIntExtra("repeat", 1), intent.getIntExtra("max_side", 1600))
        }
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
            "setup" -> open(QuickSetupFragment())
            // The setting a blocked download waits for.
            "offline", "net_models" -> open(SettingsPage.NETWORK.fragment(getString(R.string.set_network_privacy), intent.getStringExtra("open")))
            "search" -> if (!showingSection(SettingsPage.SEARCH)) open(SettingsPage.SEARCH.fragment(getString(R.string.set_search)))
            "activation" -> if (!showingSection(SettingsPage.ACTIVATION)) open(SettingsPage.ACTIVATION.fragment(getString(R.string.set_activation)))
            "history" -> open(SettingsPage.HISTORY.fragment(getString(R.string.set_history)))
        }
    }

    private fun showingSection(page: SettingsPage) =
        (supportFragmentManager.findFragmentById(R.id.container) as? SectionFragment)?.page == page

    /** Shows the tile's explanation once; a recreation or a second intent must not repeat it. */
    private fun showActivationMessage() {
        val message = intent.getStringExtra("activation_message") ?: return
        intent.removeExtra("activation_message")
        if (message !in org.quesel.capture.TileActions.MESSAGES) return
        val anchor = findViewById<android.view.View>(R.id.container)
        anchor.post {
            if (isFinishing || isDestroyed) return@post
            val snack = Snackbar.make(anchor, message, Snackbar.LENGTH_LONG)
            ViewCompat.setOnApplyWindowInsetsListener(snack.view) { v, insets ->
                v.updatePadding(bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom)
                insets
            }
            snack.show()
        }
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
            queryHint = getString(R.string.set_search_settings)
            maxWidth = Int.MAX_VALUE
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true.also { clearFocus() }
                override fun onQueryTextChange(q: String): Boolean { search(q); return true }
            })
        }
        item.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(i: MenuItem) = true.also {
                (item.actionView as SearchView).queryHint = getString(pageSearch()?.searchHint ?: R.string.set_search_settings)
            }
            override fun onMenuItemActionCollapse(i: MenuItem) = true.also { clearSearch() }
        })
        return true
    }

    /** Closing the search leaves the results now; a queued query must not pop the next page later. */
    private fun clearSearch() {
        pendingQuery = null
        window.decorView.removeCallbacks(applySearch)
        everything = false
        val fm = supportFragmentManager
        if (fm.findFragmentByTag(SearchFragment.TAG) != null) {
            fm.popBackStack(SearchFragment.TAG, FragmentManager.POP_BACK_STACK_INCLUSIVE)
            fm.executePendingTransactions()
        }
        pageSearch()?.filter("")
    }

    /** The search goes through all settings although the page has a list of its own to search. */
    private var everything = false

    /** The page that searches its own list, unless the user asked for all settings. */
    private fun pageSearch(): PageSearch? =
        if (everything) null else supportFragmentManager.findFragmentById(R.id.container) as? PageSearch

    /** Looks for what is typed in all settings instead of on this page. */
    internal fun searchEverything() {
        val view = searchItem?.actionView as? SearchView ?: return
        everything = true
        view.queryHint = getString(R.string.set_search_settings)
        search(view.query.toString())
    }

    private fun search(q: String) {
        pendingQuery = q
        window.decorView.removeCallbacks(applySearch)
        window.decorView.post(applySearch)
    }

    /** Coalesces a paste or fast typing into one update; a query before the first page settles sees it. */
    private var pendingQuery: String? = null
    private val applySearch = Runnable {
        val q = pendingQuery ?: return@Runnable
        pendingQuery = null
        if (!isFinishing && !isDestroyed) searchNow(q)
    }

    private fun searchNow(q: String) {
        pageSearch()?.let { it.filter(q); return }
        val fm = supportFragmentManager
        val shown = fm.findFragmentByTag(SearchFragment.TAG) as? SearchFragment
        when {
            q.isBlank() -> if (shown != null) {
                fm.popBackStack(SearchFragment.TAG, FragmentManager.POP_BACK_STACK_INCLUSIVE)
                fm.executePendingTransactions()
            }
            shown != null -> shown.update(q)
            else -> {
                fm.beginTransaction().replace(R.id.container, SearchFragment().apply { arguments = bundleOf("q" to q) }, SearchFragment.TAG)
                    .addToBackStack(SearchFragment.TAG).commit()
                // The next query change must find the page instead of starting a second one.
                fm.executePendingTransactions()
            }
        }
    }

    /** Opens a settings page from a search result, scrolled to [focus]. */
    fun openFromSearch(f: Fragment) {
        searchItem?.collapseActionView() // pops the search results
        supportFragmentManager.executePendingTransactions()
        open(f)
    }

    internal fun open(f: Fragment) {
        supportFragmentManager.beginTransaction().replace(R.id.container, f).addToBackStack(null).commit()
    }

    override fun onSupportNavigateUp(): Boolean { onBackPressedDispatcher.onBackPressed(); return true }

    override fun onPreferenceStartFragment(caller: PreferenceFragmentCompat, pref: Preference): Boolean {
        val name = pref.fragment ?: return false
        val f: Fragment = supportFragmentManager.fragmentFactory.instantiate(classLoader, name)
        f.arguments = Bundle(pref.extras).apply { putString("title", pref.title?.toString()) }
        open(f)
        return true
    }
}
