package org.quesel.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import org.quesel.App
import org.quesel.Prefs
import org.quesel.net.Net

/**
 * The only WebView in the app: shows a search provider's own result page inside the overlay, so
 * reverse image and web search no longer leave Quesel. Providers publish no result APIs, and
 * their pages (Lens especially) are script-rendered, so a locked-down WebView is the smallest
 * honest way to show them in-app.
 *
 * Locked down: no file/content access, no JS bridge (the only scripts the app runs are the AI
 * chat hand-over in [ChatSites], on that chat site's own pages, and the opt-in [PageTheme]
 * colours), no geolocation/camera/mic grants, no pop-up windows, no third-party cookies, no mixed
 * content, metrics and Safe Browsing pings opted out in the manifest. Links to other sites (a
 * clicked result) open in the user's browser. Cookies are first-party only and kept only if
 * "Remember search site choices" is on (needed so a consent choice made once on Google/Bing is
 * not asked again).
 */
object Web {
    // Country domains are matched as google.<cc>, google.com.<cc> or google.co.<cc> only, so a name
    // such as google.example.com or google.com.example.net does not count as Google.
    private val PROVIDER = Regex("""(^|\.)(google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})|gstatic\.com|googleusercontent\.com|""" +
        """bing\.com|microsoft\.com|msn\.com|yandex\.(com|[a-z]{2}|com\.[a-z]{2})|yastatic\.net|ya\.ru|tineye\.com|""" +
        """duckduckgo\.com|duck\.ai|startpage\.com|search\.brave\.com|ecosia\.org|qwant\.com|translate\.goog)$""")

    fun isProvider(host: String?): Boolean {
        if (host == null) return false
        if (PROVIDER.containsMatchIn(host)) return true
        val searx = Uri.parse(Prefs.searxUrl).host
        return searx != null && host == searx
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * [feature] names the network feature the panel currently serves (image search, web search,
     * translation...): every navigation and every page resource is checked against its policy and
     * the offline switch, not only the first request.
     */
    fun create(
        ctx: Context, feature: () -> String?, onExternal: (Uri) -> Unit, onPage: (String?) -> Unit, onLoaded: (String?) -> Unit = {},
        pageColor: () -> Int? = { null },
    ): WebView = WebView(ctx).apply {
        settings.apply {
            javaScriptEnabled = true // Lens, Bing and Yandex render their results with script
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            setGeolocationEnabled(false)
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = true
            saveFormData = false
            userAgentString = Net.UA // same UA as the upload, so providers serve their normal mobile page
        }
        val view = this
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(view, false) }
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (feature()?.let { Net.allowed(it) } != true) return true
                return when {
                    u.scheme != "https" && u.scheme != "http" -> true // intent:, market:, … are not followed
                    !Net.isAllowedPageUrl(u.toString()) -> true // plain HTTP only to the configured self-hosted page
                    isProvider(u.host) -> false
                    req.isForMainFrame -> { onExternal(u); true }
                    else -> false
                }
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onPage(url)
            override fun onPageFinished(view: WebView, url: String?) { theme(view, url); onLoaded(url) }
            override fun onPageCommitVisible(view: WebView, url: String?) = theme(view, url)

            /** "Match search pages to the theme" (experimental): provider pages only, see [PageTheme]. */
            private fun theme(view: WebView, url: String?) {
                val c = pageColor() ?: return
                if (isProvider(url?.let { Uri.parse(it).host })) view.evaluateJavascript(PageTheme.script(c), null)
            }

            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (feature()?.let { Net.allowed(it) } != true || !Net.isAllowedPageUrl(req.url.toString())) return blocked()
                if (req.isForMainFrame || !Prefs.webBlock || !Blocklist.blocks(req.url)) return null
                Blocklist.blocked.incrementAndGet()
                if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "blocked ${req.url.host}${req.url.path}")
                return WebResourceResponse("text/plain", "utf-8", 204, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
            }
        }
        // The lists load lazily in Blocklist.blocks() on the first request: reading and parsing a
        // 200k-line list for a panel that never shows a page was pure duplicated work.
        // Service workers fetch outside the WebViewClient, and Android does not say for which
        // WebView: a worker request must be allowed for every open result page (the strictest
        // wins), and with none open it is blocked. (Redirects of a page's resources cannot be
        // intercepted by Android at all; mixed content is off.)
        synchronized(open) { open[this] = feature }
        android.webkit.ServiceWorkerController.getInstance().apply {
            serviceWorkerWebSettings.allowContentAccess = false
            serviceWorkerWebSettings.allowFileAccess = false
            setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(req: WebResourceRequest): WebResourceResponse? {
                    val features = synchronized(open) { open.values.toList() }
                    if (features.isEmpty() || features.any { f -> f()?.let { Net.allowed(it) } != true } ||
                        !Net.isAllowedPageUrl(req.url.toString())) return blocked()
                    return if (Prefs.webBlock && Blocklist.blocks(req.url)) blocked() else null
                }
            })
        }
    }

    /** The live result WebViews and their features (null: no page shown); see [release]. */
    private val open = java.util.WeakHashMap<WebView, () -> String?>()

    /** Before destroying a WebView from [create]: its feature no longer counts, nor holds its activity.
     *  The last one drops the parsed blocklists (tens of MB of strings, read again on demand). */
    fun release(view: WebView) {
        val last = synchronized(open) { open.remove(view); open.isEmpty() }
        if (last) Blocklist.drop()
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 204, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

    /** Opens [url] in the default browser as a Custom Tab, at half height where the browser supports it. */
    fun customTab(a: android.app.Activity, url: String, heightPx: Int) {
        if (!Net.isAllowedUrl(url)) return // configured search URLs reach here too: web addresses only
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
            // A Custom Tab without a session: the extra must be present (null binder).
            .putExtras(android.os.Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            .putExtra("androidx.browser.customtabs.extra.INITIAL_ACTIVITY_HEIGHT_PX", heightPx)
            .putExtra("androidx.browser.customtabs.extra.TOOLBAR_CORNER_RADIUS_DP", 16)
            .putExtra("androidx.browser.customtabs.extra.SHARE_STATE", 2) // no share button
        // Partial-height tabs need a session or startActivityForResult.
        runCatching { a.startActivityForResult(i, 7) }
    }

    /** Cookies for [url] as kept by the WebView, to send with a native upload to the same site. */
    fun cookies(url: String): String? = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
    fun storeCookies(url: String, setCookie: List<String>?) {
        if (setCookie.isNullOrEmpty()) return
        val cm = CookieManager.getInstance()
        setCookie.forEach { cm.setCookie(url, it) }
    }

    /** Cookies and site storage; with [view] also the HTTP cache (pages with the search in them). */
    fun clearData(view: WebView? = null) {
        view?.clearCache(true)
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
    }
}

/**
 * Ad and tracker hosts not loaded by the in-app result pages: a short built-in list (the ad,
 * analytics and logging endpoints the search providers' pages call), the user's downloaded
 * blocklists (one app-private file per URL, fetched only on request) and free-text extra hosts.
 * All are merged into one lookup set; a host also blocks its subdomains, as before.
 */
object Blocklist {
    private val HOSTS = setOf(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "google-analytics.com", "googletagmanager.com",
        "googletagservices.com", "adservice.google.com", "app-measurement.com", "adtrafficquality.google", "imasdk.googleapis.com",
        "bat.bing.com", "clarity.ms", "scorecardresearch.com", "mc.yandex.ru", "mc.yandex.com", "an.yandex.ru", "yandexadexchange.net",
        "adfox.ru", "ads.yahoo.com", "connect.facebook.net", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
        "amazon-adsystem.com", "adnxs.com", "rubiconproject.com", "pubmatic.com", "openx.net", "casalemedia.com", "moatads.com",
        "quantserve.com", "hotjar.com", "mouseflow.com", "segment.io", "mixpanel.com", "nr-data.net", "adsrvr.org", "sentry.io",
    )
    /** Logging endpoints on the providers' own hosts: host suffix to path prefixes. */
    private val PATHS = mapOf(
        "google.com" to listOf("/gen_204", "/client_204", "/log"),
        "play.google.com" to listOf("/log"), "bing.com" to listOf("/fd/ls/"),
        "yandex.com" to listOf("/clck/"), "yandex.ru" to listOf("/clck/"),
    )
    /** Hosts from the user's downloaded lists and the free-text list, merged; null until first loaded. */
    @Volatile private var own: Set<String>? = null
    val blocked = java.util.concurrent.atomic.AtomicInteger()
    private val dir get() = java.io.File(App.instance.filesDir, "blocklists")
    /** One downloaded user list and its host count. */
    data class ListInfo(val url: String, val hosts: Int)
    /**
     * Called on the WebView's request thread: the first request of a cold start waits for the
     * user's lists, so no page loads before they apply.
     */
    fun blocks(u: Uri): Boolean {
        val own = own ?: synchronized(this) { own ?: load() }
        var h = u.host?.lowercase() ?: return false
        val path = u.path.orEmpty()
        while (true) {
            if (h in HOSTS || h in own) return true
            // "/x/" is a prefix, "/x" the exact path ("/log" must not catch "/logos/…").
            PATHS[h]?.let { ps -> if (ps.any { if (it.endsWith("/")) path.startsWith(it) else path == it }) return true }
            val dot = h.indexOf('.'); if (dot < 0 || h.indexOf('.', dot + 1) < 0) return false
            h = h.substring(dot + 1)
        }
    }
    /** Loads the cached lists from disk into the lookup set. */
    fun load(): Set<String> {
        val gen = generation
        val set = cachedHosts() + org.quesel.core.net.BlocklistParser.parse(Prefs.blocklistExtra)
        synchronized(this) { if (gen == generation) own = set }; return set
    }

    @Volatile private var generation = 0 // a load running across [drop] must not restore the set
    /** Forgets the parsed lists (the next [blocks] reads them again); never waits for a running parse. */
    fun drop() = synchronized(this) { generation++; own = null }

    private fun cachedHosts(): Set<String> = HashSet<String>().apply {
        for (url in Prefs.blocklistUrls) {
            val f = fileFor(url)
            if (f.exists()) runCatching { f.forEachLine { if (it.isNotBlank()) add(it) } }
        }
    }

    /** Per-list host counts for the settings summary (no network). */
    fun cached(): List<ListInfo> = Prefs.blocklistUrls.mapNotNull { url ->
        val f = fileFor(url)
        if (!f.exists()) null else ListInfo(url, hostCount(url, f))
    }

    /** The count is stored when a list is written: counting a 5 MB list again on every settings resume was visible. */
    private fun hostCount(url: String, f: java.io.File): Int {
        val key = countKey(url)
        Prefs.sp.getInt(key, -1).takeIf { it >= 0 }?.let { return it }
        val n = runCatching { f.useLines { lines -> lines.count { it.isNotBlank() } } }.getOrDefault(0)
        Prefs.put(key, n)
        return n
    }

    private fun countKey(url: String) = "blocklist_hosts_" + fileFor(url).name
    /**
     * Downloads [urls] (by default every configured list) and returns each list's host count.
     * One update at a time; every list is downloaded and staged before any cached list is
     * replaced, so a failed download leaves all of them as they were.
     */
    fun update(urls: List<String> = Prefs.blocklistUrls): List<ListInfo> = synchronized(updating) {
        val out = ArrayList<ListInfo>()
        val staged = ArrayList<Pair<java.io.File, java.io.File>>()
        try {
            for (url in urls) {
                val hosts = fetch(url)
                if (hosts.isEmpty()) throw java.io.IOException("No host names found at $url")
                val f = fileFor(url)
                staged += stage(f, hosts) to f
                out += ListInfo(url, hosts.size)
            }
            for ((tmp, f) in staged) if (!tmp.renameTo(f)) throw java.io.IOException("Could not store ${f.name}")
            out.forEach { Prefs.put(countKey(it.url), it.hosts) }
        } finally {
            staged.forEach { it.first.delete() }
        }
        // Drop caches of lists the user removed.
        val keep = Prefs.blocklistUrls.map { fileFor(it).name }.toSet()
        dir.listFiles()?.filter { it.isFile && it.name !in keep }?.forEach { it.delete() }
        drop() // the next page request reads the new files
        out
    }

    /** Held while lists download (not the lookup's lock, which a page load may wait on). */
    private val updating = Any()
    private fun fetch(url: String): Set<String> {
        var current = url
        for (hop in 0..5) {
            val r = Net.request(Net.MODELS, current, maxBytes = 16 shl 20)
            if (r.code in 300..399) {
                current = Net.requireHttpsRedirect(r.location ?: throw java.io.IOException("HTTP ${r.code} without a Location for $current"))
                continue
            }
            if (r.code != 200) throw java.io.IOException("HTTP ${r.code} for $current")
            return org.quesel.core.net.BlocklistParser.parse(r.text)
        }
        throw java.io.IOException("Too many redirects for $url")
    }

    /** Writes [hosts] next to [f] for [update] to move into place. */
    private fun stage(f: java.io.File, hosts: Set<String>): java.io.File {
        f.parentFile!!.mkdirs()
        return java.io.File(f.path + ".part").also { tmp -> tmp.bufferedWriter().use { w -> hosts.sorted().forEach { w.write(it); w.write("\n") } } }
    }

    private fun fileFor(url: String): java.io.File {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return java.io.File(dir, digest.joinToString("") { "%02x".format(it) } + ".txt")
    }
}
