package org.quesel.ui

import android.os.SystemClock
import android.net.Uri
import android.webkit.WebView
import org.json.JSONArray
import org.json.JSONObject
import org.quesel.App
import org.quesel.R
import org.quesel.Work

/**
 * AI chats on the web that take pictures without an account: Duck.ai and Ask Brave. Neither has
 * an API, so the result panel shows the chat page and a short script puts the pictures in its
 * upload field, types the question and presses send; terms dialogs are left to the user, and
 * unsupported page changes are reported instead of guessed. Selectors are the sites' own names,
 * test ids and aria-labels, resolved when shown.
 */
object ChatSites {
    class Site(
        val id: String, @androidx.annotation.StringRes val nameRes: Int, val url: String, val host: String,
        val box: String, val file: String, val send: String,
        /** One element per attached picture, shown once the page has read it. */
        val attached: String,
        /** Shown while pressing send would accept the site's terms; null when it never does. */
        val terms: String?,
        /** Whether the upload field takes several pictures; otherwise the areas go as one picture. */
        val manyImages: Boolean,
    ) { val name: String get() = App.instance.getString(nameRes) }

    val ALL = listOf(
        Site("duckai", R.string.set_duck_ai, "https://duck.ai/", "duck.ai",
            box = "textarea[name=\"user-prompt\"]", file = "input[type=\"file\"][name=\"upload\"]",
            send = "form[data-chat-footer] button[type=\"submit\"]", attached = "[data-testid=\"image-root\"]",
            terms = "[data-testid=\"duckai-tos-inline-disclaimer\"]", manyImages = true),
        Site("brave", R.string.set_ask_brave, "https://search.brave.com/ask", "search.brave.com",
            box = "#tap-input-field", file = "input.tap-image-input",
            send = "button.tap-input-primary-button", attached = ".tap-input-attachment", terms = null, manyImages = false),
    )

    fun site(id: String) = ALL.firstOrNull { it.id == id } ?: ALL[0]
    const val DEFAULT_PROMPT = "What is this?"
    /** What a finished script reports, other than "sent". */
    fun problem(state: String, site: Site): String = when (state) {
        "no-box" -> App.instance.getString(R.string.set_chat_no_box, site.name)
        "no-upload" -> App.instance.getString(R.string.set_chat_no_upload, site.name)
        "no-attach" -> App.instance.getString(R.string.set_chat_no_attach, site.name)
        "terms" -> App.instance.getString(R.string.set_chat_terms, site.name)
        "not-ready" -> App.instance.getString(R.string.set_chat_not_ready, site.name)
        "wrong-site" -> App.instance.getString(R.string.set_chat_wrong_site, site.name)
        else -> App.instance.getString(R.string.set_chat_state, site.name, state)
    }

    /** One hand-over: the script to run on the chat page and the pictures it fetches. */
    class Prepared(val script: String, internal val token: String)
    /**
     * The script for one hand-over; the pictures stay in [ChatHandoff]. A nonce kept in the page's
     * session storage marks it sent, so a page that reloads after sending does not ask twice.
     */
    fun script(site: Site, images: List<ByteArray>, text: String): Prepared {
        val token = ChatHandoff.offer(site.host, images)
        val urls = JSONArray().apply { images.indices.forEach { put(ChatHandoff.url(token, it)) } }
        val sel = JSONObject().put("box", site.box).put("file", site.file).put("send", site.send)
            .put("attached", site.attached).put("terms", site.terms ?: JSONObject.NULL)
        val nonce = java.util.UUID.randomUUID().toString()
        return Prepared("($FILL)(${JSONObject.quote(site.host)}, $sel, $urls, ${JSONObject.quote(text)}, ${JSONObject.quote(nonce)})", token)
    }

    private const val STATE = "window.__queselChat ? window.__queselChat.state : null"
    // Transient script states mean it is still working, not a final problem.
    private val RUNNING = setOf("waiting", "uploading", "attaching", "filled")

    /** The problem matching the stage the script was still in when the hand-over timed out. */
    internal fun timeoutState(state: String) = when (state) {
        "uploading" -> "no-upload"; "attaching" -> "no-attach"; "filled" -> "not-ready"; else -> "no-box"
    }

    private val FILL = """
        function (host, sel, imgs, text, nonce) {
          if (window.__queselChat) return;
          var st = window.__queselChat = { state: 'waiting' };
          var key = 'queselChat-' + nonce;
          function q(s) { return document.querySelector(s); }
          function wait(f, ms) {
            return new Promise(function (res) {
              var t0 = Date.now();
              (function tick() { var v = f(); if (v || Date.now() - t0 > ms) res(v || null); else setTimeout(tick, 250); })();
            });
          }
          (async function () {
            if (location.hostname !== host) { st.state = 'wrong-site'; return; }
            if (sessionStorage.getItem(key)) { st.state = 'sent'; return; }
            var box = await wait(function () { return q(sel.box); }, 180000);
            if (!box) { st.state = 'no-box'; return; }
            if (imgs.length) {
              st.state = 'uploading';
              var files = await Promise.all(imgs.map(function (url, i) {
                return fetch(url, { credentials: 'omit', cache: 'no-store' }).then(function (r) {
                  if (!r.ok) throw new Error('picture ' + r.status);
                  return r.blob();
                }).then(function (b) { return new File([b], 'selection-' + (i + 1) + '.jpg', { type: 'image/jpeg' }); });
              }));
              function attached() { return document.querySelectorAll(sel.attached).length >= imgs.length; }
              // A page that has just loaded may not listen yet and drop the files: hand them over
              // again, soon at first, until the page shows them. A page that took them empties
              // its field and is still reading them; handing them over again there would attach
              // them twice, so it only gets more time. Sending before the pictures show would
              // send the words alone.
              for (var tries = 0; tries < 12 && !attached(); tries++) {
                var input = q(sel.file);
                if (!input) { st.state = 'no-upload'; return; }
                st.state = 'attaching';
                if (tries === 0 || input.files.length) {
                  var dt = new DataTransfer();
                  files.forEach(function (f) { dt.items.add(f); });
                  input.files = dt.files;
                  input.dispatchEvent(new Event('change', { bubbles: true }));
                }
                await wait(attached, [400, 700, 1000, 1500][tries] || 3000);
              }
              if (!attached()) { st.state = 'no-attach'; return; }
            }
            function type() {
              box = q(sel.box) || box;
              if (box.value === text) return;
              box.focus();
              var proto = Object.getPrototypeOf(box);
              var desc = Object.getOwnPropertyDescriptor(proto, 'value') || Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value') || Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value');
              desc.set.call(box, text);
              box.dispatchEvent(new Event('input', { bubbles: true }));
            }
            type();
            st.state = 'filled';
            var send = await wait(function () { type(); var b = q(sel.send); return b && !b.disabled ? b : null; }, 60000);
            if (!send) { st.state = 'not-ready'; return; }
            // On a site whose send button can accept its terms, the script presses it only after
            // the user has pressed it themselves once here: a missing disclaimer alone (the site
            // may have renamed it) is not taken as acceptance.
            if (sel.terms && (q(sel.terms) || localStorage.getItem('quesel-terms-ok') !== '1')) {
              send.addEventListener('click', function (e) { if (e.isTrusted) localStorage.setItem('quesel-terms-ok', '1'); }, { once: true });
              st.state = 'terms'; return;
            }
            sessionStorage.setItem(key, '1');
            send.click();
            st.state = 'sent';
          })().catch(function (e) { st.state = 'error: ' + e; });
        }
    """.trimIndent()

    /**
     * Runs [prepared]'s script on every page of [host] that [web] finishes loading, until the script reports
     * that it sent or gave up; [done] gets "sent" or the reason. Pages of other hosts get nothing.
     */
    class Fill(private val web: WebView, private val host: String, private val prepared: Prepared, private val done: (String) -> Unit) {
        private var over = false
        private var polling = false
        private val start = SystemClock.elapsedRealtime()
        /** The polling loop's cancellation: cancelling removes the queued poll and stops the next. */
        private val work = Work()
        fun onLoaded(url: String?) {
            if (over || url == null) return
            // A redirect can change the host's case; only an HTTPS page of this site gets the script.
            val page = Uri.parse(url)
            if (page.scheme?.lowercase() != "https" || !page.host.equals(host, ignoreCase = true)) return
            web.evaluateJavascript(prepared.script, null)
            if (!polling) { polling = true; poll() }
        }

        fun cancel() { finish(); work.cancel() }
        /** No more scripts or polls; the pictures are released. */
        private fun finish() {
            over = true
            ChatHandoff.release(prepared.token)
        }

        private fun poll() {
            work.postDelayed(1000) {
                web.evaluateJavascript(STATE) { v ->
                    if (over) return@evaluateJavascript
                    val s = v?.removeSurrounding("\"").orEmpty()
                    when {
                        s == "sent" || (s.isNotEmpty() && s != "null" && s !in RUNNING) -> { finish(); done(s) }
                        SystemClock.elapsedRealtime() - start > 5 * 60_000 -> { finish(); done(timeoutState(s)) }
                        else -> poll()
                    }
                }
            }
        }
    }
}
