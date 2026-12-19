package org.quesel.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.quesel.App
import org.quesel.Prefs
import org.quesel.R
import org.quesel.runSafely
import org.quesel.core.net.Feature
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
    // such as google.example.com or google.com.example.net does not count as Google. Not
    // googleusercontent.com (anyone's hosted content) nor translate.goog (Google's proxy for any
    // site): pages there are other sites and open in the browser, without the page theme script.
    private val PROVIDER = Regex("""(^|\.)(google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})|gstatic\.com|""" +
        """bing\.com|microsoft\.com|msn\.com|yandex\.(com|[a-z]{2}|com\.[a-z]{2})|yastatic\.net|ya\.ru|tineye\.com|""" +
        """duckduckgo\.com|duck\.ai|startpage\.com|search\.brave\.com|ecosia\.org|qwant\.com)$""", RegexOption.IGNORE_CASE)

    /**
     * Hosts under the providers' domains that are not search: pages anyone can publish (Sites,
     * Docs, Drive, Apps Script web apps, Groups, Forms, Colab, Microsoft's forum, Yandex Disk)
     * and the user's own mail and account pages. They open in the browser and never get the page
     * theme script. Matched at any depth, so a.sites.google.com is caught as well.
     */
    private val USER_CONTENT = Regex("""(^|\.)((sites|docs|drive|script|groups|forms|colab|books|earth|jamboard|mail|myaccount)\.google\.|""" +
        """answers\.microsoft\.com$|(disk|mail)\.yandex\.)""", RegexOption.IGNORE_CASE)

    fun isProvider(host: String?): Boolean {
        if (host == null) return false
        if (PROVIDER.containsMatchIn(host) && !USER_CONTENT.containsMatchIn(host)) return true
        // The search servers the user configured are providers too: their result pages stay in-app.
        return listOf(Prefs.searxUrl, Prefs.textCustomUrl, Prefs.imageCustomUrl)
            .any { it.isNotEmpty() && Uri.parse(it).host.equals(host, ignoreCase = true) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    /**
     * [feature] names the network feature the panel currently serves (image search, web search,
     * translation...): every navigation and every page resource is checked against its policy and
     * the offline switch, not only the first request. [onGone] runs when the page's renderer died:
     * the WebView is already released and destroyed, and the host must drop its reference.
     */
    fun create(
        ctx: Context, feature: () -> Feature?, onExternal: (Uri) -> Unit, onPage: (String?) -> Unit, onLoaded: (String?) -> Unit = {},
        pageColor: () -> Int? = { null }, onGone: (WebView) -> Unit = {},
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
        // Pages are cleared when they close, but a process killed with a page open never got
        // there: the first page of a process starts from nothing when keeping cookies is off.
        if (!startCleared) {
            startCleared = true
            if (!Prefs.webKeepCookies) runSafely { WebClear.clearData(view) }
        }
        CookieManager.getInstance().apply { setAcceptCookie(true); setAcceptThirdPartyCookies(view, false) }
        webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
            override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult) = pageDialog(result)
            override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult) = pageDialog(result)
            override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult) =
                pageDialog(result)
            // "Leave this page?": when silenced, the page is left, as the user asked.
            override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
                if (Prefs.webPageDialogs) return false
                result.confirm(); return true
            }

            /**
             * A page's alert, confirm or prompt: the WebView's own dialog when the user allows page
             * dialogs, otherwise answered as dismissed (confirm is false, prompt is null) unseen.
             */
            private fun pageDialog(result: JsResult): Boolean {
                if (Prefs.webPageDialogs) return false
                result.cancel(); return true
            }
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url
                if (feature()?.let { Net.allowed(it) } != true) return true
                return when {
                    u.scheme != "https" && u.scheme != "http" -> true // intent:, market:, … are not followed
                    // A clicked result on another site opens in the browser, plain HTTP ones too:
                    // the in-app page rule below is about what this WebView loads, not the browser.
                    req.isForMainFrame && !isProvider(u.host) -> { onExternal(u); true }
                    !Net.isAllowedPageUrl(u.toString()) -> true // plain HTTP only to the configured self-hosted page
                    isProvider(u.host) -> false
                    // A frame inside the page navigating to another site: not followed. (A frame's
                    // first load does not pass here; Android cannot tell it from other resources.)
                    else -> true
                }
            }
            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = onPage(url)
            override fun onPageFinished(view: WebView, url: String?) { theme(view, url); onLoaded(url) }
            override fun onPageCommitVisible(view: WebView, url: String?) = theme(view, url)

            /**
             * The renderer crashed or Android killed it for memory. Unhandled, Android then kills
             * the whole app process, the accessibility service included. A WebView whose renderer
             * is gone cannot be used again: it is released here and the host makes a new one.
             */
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                release(view)
                (view.parent as? android.view.ViewGroup)?.removeView(view)
                view.destroy()
                onGone(view)
                return true
            }

            /** "Match search pages to the theme" (experimental): provider pages only, see [PageTheme]. */
            private fun theme(view: WebView, url: String?) {
                val c = pageColor() ?: return
                if (isProvider(url?.let { Uri.parse(it).host })) view.evaluateJavascript(PageTheme.script(c), null)
            }

            override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                if (!WebClear.await()) return blocked()
                if (feature()?.let { Net.allowed(it) } != true || !Net.isAllowedPageUrl(req.url.toString())) return blocked()
                if (req.url.scheme == "http" && !org.quesel.net.LocalPin.resolvesLocally(req.url.host.orEmpty())) return blocked()
                // Form posts and scripted loads can skip shouldOverrideUrlLoading: no other site in the page frame.
                if (req.isForMainFrame && !isProvider(req.url.host)) return blocked()
                // The pictures an AI chat page fetches for its hand-over come from memory, not the site.
                ChatHandoff.serve(req)?.let { return it }
                if (req.isForMainFrame || !Prefs.webBlock || !Blocklist.blocks(req.url)) return null
                // The host only: a path can carry identifiers.
                if (org.quesel.BuildConfig.DEBUG) android.util.Log.d("Quesel", "blocked a request to ${req.url.host}")
                return WebResourceResponse("text/plain", "utf-8", 204, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
            }
        }
        // The lists load lazily in Blocklist.blocks() on the first request: reading and parsing a
        // 200k-line list for a panel that never shows a page was pure duplicated work.
        // Service workers fetch outside the WebViewClient, and Android does not say for which
        // WebView: a worker request must be allowed for every open result page (the strictest
        // wins), and with none open it is blocked. (Redirects of a page's resources cannot be
        // intercepted by Android at all; mixed content is off.)
        val first = synchronized(open) { open[this] = feature; open.size == 1 }
        if (first) Prefs.sp.registerOnSharedPreferenceChangeListener(networkRules)
        // One client for the process: it holds no state of its own and reads [open].
        if (!workerClientSet) android.webkit.ServiceWorkerController.getInstance().apply {
            serviceWorkerWebSettings.allowContentAccess = false
            serviceWorkerWebSettings.allowFileAccess = false
            setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(req: WebResourceRequest): WebResourceResponse? {
                    if (!WebClear.await()) return blocked()
                    val features = synchronized(open) { open.values.toList() }
                    if (features.isEmpty() || features.any { f -> f()?.let { Net.allowed(it) } != true } ||
                        !Net.isAllowedPageUrl(req.url.toString())) return blocked()
                    if (req.url.scheme == "http" && !org.quesel.net.LocalPin.resolvesLocally(req.url.host.orEmpty())) return blocked()
                    // A chat site's service worker may make the hand-over fetch on the page's behalf.
                    ChatHandoff.serve(req)?.let { return it }
                    return if (Prefs.webBlock && Blocklist.blocks(req.url)) blocked() else null
                }
            })
            workerClientSet = true
        }
    }

    /** Whether the service worker client is installed; main thread only, like [create]. */
    private var workerClientSet = false

    /** The live result WebViews and their features (null: no page shown); see [release]. */
    private val open = java.util.WeakHashMap<WebView, () -> Feature?>()

    /** Before destroying a WebView from [create]: its feature no longer counts, nor holds its activity.
     *  The last one drops the parsed blocklists (tens of MB of strings, read again on demand). */
    fun release(view: WebView) {
        val last = synchronized(open) { open.remove(view); open.isEmpty() }
        if (last) { Blocklist.drop(); Prefs.sp.unregisterOnSharedPreferenceChangeListener(networkRules) }
    }

    /**
     * Offline turned on, or a page's feature switched off, while the page is open: the page stays
     * as it is, but loads nothing new. The request checks already refuse each new request; this
     * also stops a load in progress and the loads Android does not pass through them (a
     * resource's redirects). Kept in a field: the preferences hold their listeners weakly.
     */
    private val networkRules = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "offline" || key?.startsWith("net_") == true) synchronized(open) { open.toList() }.forEach { (v, f) -> syncNetwork(v, f) }
    }

    private fun syncNetwork(view: WebView, feature: () -> Feature?) {
        // No page kind yet (nothing shown): the request checks decide when a page loads.
        val allowed = Net.allowed(feature() ?: return)
        if (view.settings.blockNetworkLoads == allowed) {
            view.settings.blockNetworkLoads = !allowed
            if (!allowed) view.stopLoading()
        }
    }

    private fun blocked() = WebResourceResponse("text/plain", "utf-8", 204, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))

    /**
     * Opens [url] in the default browser as a Custom Tab, at half height where the browser supports
     * it. False when nothing opened it (no browser, or not a web address): the caller tells the user.
     */
    fun customTab(a: android.app.Activity, url: String, heightPx: Int): Boolean {
        if (!Net.isAllowedUrl(url)) return false // configured search URLs reach here too: web addresses only
        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
            // A Custom Tab without a session: the extra must be present (null binder).
            .putExtras(android.os.Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
            .putExtra("androidx.browser.customtabs.extra.INITIAL_ACTIVITY_HEIGHT_PX", heightPx)
            .putExtra("androidx.browser.customtabs.extra.TOOLBAR_CORNER_RADIUS_DP", 16)
            .putExtra("androidx.browser.customtabs.extra.SHARE_STATE", 2) // no share button
        // Partial-height tabs need a session or startActivityForResult. No browser at all fails here.
        return runSafely { a.startActivityForResult(i, 7) }.isSuccess
    }

    /** The site-data generation an upload on this thread saw when it read its cookies. */
    private val uploadGeneration = ThreadLocal<Int>()
    /** Cookies for [url] as kept by the WebView, to send with a native upload to the same site. */
    fun cookies(url: String): String? { // no WebView installed or updating: the upload goes without cookies
        uploadGeneration.set(WebClear.generation)
        return runSafely { if (WebClear.await()) CookieManager.getInstance().getCookie(url) else null }.getOrNull()
    }
    fun warmCookies(url: String) = runSafely { if (WebClear.await()) CookieManager.getInstance().getCookie(url) }.getOrNull() // warms the store off main, without claiming an upload on this thread
    /** Keeps an upload's cookies for the result page (none without a WebView): only for the upload that read
     *  [cookies] on this thread, and only if no site-data clear started since, which they would undo. */
    fun storeCookies(url: String, setCookie: List<String>?) {
        val seen = uploadGeneration.get()
        uploadGeneration.remove()
        if (setCookie.isNullOrEmpty() || seen == null) return
        org.quesel.runSafely {
            val cm = CookieManager.getInstance()
            if (synchronized(WebClear.siteDataLock) { (seen == WebClear.generation).also { if (it) setCookie.forEach { c -> cm.setCookie(url, c) } } }) cm.flush()
        }.onFailure { if (org.quesel.BuildConfig.DEBUG) android.util.Log.w("Quesel", "cookies not stored: ${it.javaClass.simpleName}") }
    }

    /** Whether this process already cleared what an earlier one left; main thread only. */
    private var startCleared = false

    /**
     * Loads [url] in a view from [create]. The same view shows pages of different features (and a
     * Wi-Fi-only rule can change with the network), so its network block is set again from the
     * feature it shows now. While site data is still being cleared the load waits for it; if the
     * removal does not report back in time, [failed] is told and nothing loads. Main thread.
     */
    fun load(view: WebView, url: String, failed: (Throwable) -> Unit) {
        synchronized(open) { open[view] }?.let { syncNetwork(view, it) }
        val gen = (navigation[view] ?: 0) + 1
        navigation[view] = gen
        // Still this view's latest navigation: not released (destroyed), closed ([blank]) or
        // replaced by a newer load while the removal ran.
        fun current() = navigation[view] == gen && synchronized(open) { view in open }
        WebClear.whenCleared({
            if (current()) {
                // The rule may have changed during the wait (Wi-Fi lost): set it again right before the load.
                synchronized(open) { open[view] }?.let { syncNetwork(view, it) }
                view.loadUrl(url)
            }
        }, { if (current()) failed(java.io.IOException(App.instance.getString(R.string.net_clear_pending))) })
    }

    /** The latest [load] of each view; main thread only. A waiting load that is no longer the latest never starts. */
    private val navigation = java.util.WeakHashMap<WebView, Int>()

    /** Closes [view]'s page: a load still waiting for the site data removal is dropped, and the view shows nothing. Main thread. */
    fun blank(view: WebView) {
        navigation[view] = (navigation[view] ?: 0) + 1
        view.stopLoading(); view.loadUrl("about:blank"); view.clearHistory()
    }
}
