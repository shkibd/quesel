package org.quesel.ui

import org.json.JSONObject
import org.quesel.App
import org.quesel.R

/**
 * The second way to name a song: AHA Music's upload page, shown in the result panel. As with the
 * AI chats ([ChatSites]) a short script puts the recording in the page's own file field and presses its
 * button; the recording comes from [ChatHandoff]. Unlike the fingerprint lookup the page gets the sound itself,
 * so it only opens on the user's own tap.
 */
object SoundPage {
    const val ID = "aha"
    const val HOST = "aha-music.com"
    const val URL = "https://aha-music.com/upload"
    val name: String get() = App.instance.getString(R.string.ov_aha_music)

    /** The script that hands [wav] to the page; the recording waits in [ChatHandoff]. */
    fun script(wav: ByteArray): ChatSites.Prepared {
        val token = ChatHandoff.offer(HOST, listOf(wav), "audio/wav")
        return ChatSites.Prepared("($GIVE)(${JSONObject.quote(HOST)}, ${JSONObject.quote(ChatHandoff.url(token, 0))})", token)
    }

    /** What to tell the user when the script reports [state] instead of "sent". */
    fun problem(state: String): String = App.instance.getString(if (state == "no-start") R.string.ov_aha_start else R.string.ov_aha_changed)

    private val GIVE = """
        function (host, url) {
          if (window.__queselChat) return;
          var st = window.__queselChat = { state: 'waiting' };
          function wait(f, ms) {
            return new Promise(function (res) {
              var t0 = Date.now();
              (function tick() { var v = f(); if (v || Date.now() - t0 > ms) res(v || null); else setTimeout(tick, 250); })();
            });
          }
          function field() { return document.querySelector('input[type="file"][accept*="audio"]'); }
          (async function () {
            if (location.hostname !== host) { st.state = 'wrong-site'; return; }
            var input = await wait(field, 60000);
            if (!input) { st.state = 'no-upload'; return; }
            st.state = 'uploading';
            var blob = await fetch(url, { credentials: 'omit', cache: 'no-store' }).then(function (r) {
              if (!r.ok) throw new Error('recording ' + r.status);
              return r.blob();
            });
            var file = new File([blob], 'sound.wav', { type: 'audio/wav' });
            st.state = 'attaching';
            // The page may not listen yet right after it loaded: it takes the field away once it has the file.
            for (var tries = 0; tries < 8 && input; tries++) {
              var dt = new DataTransfer();
              dt.items.add(file);
              input.files = dt.files;
              input.dispatchEvent(new Event('change', { bubbles: true }));
              await wait(function () { return !field(); }, 1500);
              input = field();
            }
            if (input) { st.state = 'no-upload'; return; }
            var start = await wait(function () { var b = document.querySelector('button.identify-btn'); return b && !b.disabled ? b : null; }, 15000);
            if (!start) { st.state = 'no-start'; return; }
            start.click();
            st.state = 'sent';
            var result = await wait(function () { return document.querySelector('.upload-result-display'); }, 60000);
            if (result) result.scrollIntoView({ block: 'center' });
          })().catch(function (e) { st.state = 'error: ' + e; });
        }
    """.trimIndent()
}
