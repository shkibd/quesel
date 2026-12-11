package org.quesel.ui

import org.json.JSONObject

/**
 * Experimental, off by default ("Match search pages to the theme"): repaints the background of a
 * result page shown in the panel with the panel's own colour, so a search page looks like part of
 * the overlay. It only changes colours, through a style sheet and a class on elements that carry
 * the page's own background; it sends nothing and reads only computed background colours.
 *
 * Only a page whose background is already light under a light theme, or dark under a dark one, is
 * repainted: the page's text colours stay as they are, so swapping a white page for a dark panel
 * colour would make its text unreadable. Pages follow the app's light or dark theme themselves
 * where they support it.
 */
object PageTheme {
    /** The script for a page; [bg] is the panel colour (ARGB). */
    fun script(bg: Int): String {
        val css = String.format("#%06X", bg and 0xFFFFFF)
        val rgb = "[${(bg shr 16) and 255},${(bg shr 8) and 255},${bg and 255}]"
        return "($JS)(${JSONObject.quote(css)}, $rgb)"
    }

    private val JS = """
        function (css, want) {
          if (window.__queselTheme) return;
          window.__queselTheme = true;
          // getComputedStyle serializes colours as rgb()/rgba(), but CSS Color 4 also allows the
          // space form with a slash alpha, so take both comma and space separators (and an alpha
          // that may be a percentage).
          function rgb(c) {
            var m = /^rgba?\(([^)]*)\)/i.exec(c || '');
            if (!m) return null;
            var s = m[1].trim(), a = 1, slash = s.indexOf('/');
            if (slash >= 0) {
              var av = s.slice(slash + 1).trim();
              a = av.indexOf('%') >= 0 ? parseFloat(av) / 100 : parseFloat(av);
              s = s.slice(0, slash).trim();
            }
            var raw = s.indexOf(',') >= 0 ? s.split(',') : s.split(/\s+/);
            if (raw.length > 3) a = raw[3].indexOf('%') >= 0 ? parseFloat(raw[3]) / 100 : parseFloat(raw[3]);
            var p = raw.map(parseFloat);
            return p.length >= 3 && p[0] >= 0 && p[1] >= 0 && p[2] >= 0 && a >= 0.9 ? p.slice(0, 3) : null;
          }
          function light(p) { return (0.2126 * p[0] + 0.7152 * p[1] + 0.0722 * p[2]) > 140; }
          function near(a, b) { return a && b && Math.abs(a[0] - b[0]) + Math.abs(a[1] - b[1]) + Math.abs(a[2] - b[2]) < 24; }
          function start() {
            var base = rgb(getComputedStyle(document.body).backgroundColor) ||
              rgb(getComputedStyle(document.documentElement).backgroundColor) || [255, 255, 255];
            if (light(base) !== light(want)) return; // the page's text would lose its contrast
            var st = document.createElement('style');
            st.textContent = 'html,body{background-color:' + css + ' !important}' +
              '.quesel-bg{background-color:transparent !important}';
            (document.head || document.documentElement).appendChild(st);
            // Each element is looked at once; later results are checked as they are added, not by
            // scanning the whole page again. Large pages are read in idle batches: one synchronous
            // getComputedStyle walk over every element would freeze a long search page.
            var seen = new WeakSet();
            function check(e) {
              if (seen.has(e)) return;
              seen.add(e);
              if (near(rgb(getComputedStyle(e).backgroundColor), base)) e.classList.add('quesel-bg');
            }
            var idle = window.requestIdleCallback
              ? function (f) { window.requestIdleCallback(f, { timeout: 200 }); }
              : function (f) { setTimeout(f, 16); };
            function under(root) {
              check(root);
              var els = root.getElementsByTagName('*'), i = 0;
              function more() {
                var end = Math.min(i + 300, els.length);
                for (; i < end; i++) check(els[i]);
                if (i < els.length) idle(more);
              }
              more();
            }
            under(document.body);
            var added = [];
            new MutationObserver(function (records) {
              records.forEach(function (r) {
                r.addedNodes.forEach(function (n) { if (n.nodeType === 1) added.push(n); });
              });
              if (added.length === 0 || added.queued) return;
              added.queued = true;
              setTimeout(function () {
                var batch = added; added = [];
                batch.forEach(function (n) { if (n.isConnected) under(n); });
              }, 300);
            }).observe(document.body, { childList: true, subtree: true });
          }
          if (document.body) start(); else document.addEventListener('DOMContentLoaded', start);
        }
    """.trimIndent()
}
