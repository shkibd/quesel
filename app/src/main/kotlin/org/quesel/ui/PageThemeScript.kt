package org.quesel.ui

/** The page script [PageTheme.script] wraps with the panel's colour; see [PageTheme]. */
internal val PAGE_THEME_JS = """
    function (css, want) {
      if (window.__queselTheme) return;
      window.__queselTheme = true;
      // getComputedStyle serializes colours as rgb()/rgba(), but CSS Color 4 also allows the
      // space form with a slash alpha, so take both comma and space separators (and an alpha
      // that may be a percentage).
      function rgb(c) {
        var m = /^rgba?\(([^)]*)\)/i.exec(c || '');
        if (!m) return null;
        var s = m[1].trim();
        var a = 1;
        var slash = s.indexOf('/');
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
      function light(p) {
        return (0.2126 * p[0] + 0.7152 * p[1] + 0.0722 * p[2]) > 140;
      }
      function near(a, b) {
        return a && b && Math.abs(a[0] - b[0]) + Math.abs(a[1] - b[1]) + Math.abs(a[2] - b[2]) < 24;
      }
      function start() {
        var base = rgb(getComputedStyle(document.body).backgroundColor) ||
          rgb(getComputedStyle(document.documentElement).backgroundColor) || [255, 255, 255];
        if (light(base) !== light(want)) return; // the page's text would lose its contrast
        var st = document.createElement('style');
        st.textContent = 'html,body{background-color:' + css + ' !important}' +
          '.quesel-bg{background-color:transparent !important}';
        (document.head || document.documentElement).appendChild(st);
        // Each element is looked at once; later additions are checked as they arrive. Large
        // pages are read in idle batches: one synchronous walk would freeze a long search page.
        var seen = new WeakSet();
        function matches(e) {
          if (seen.has(e)) return false;
          seen.add(e);
          return near(rgb(getComputedStyle(e).backgroundColor), base);
        }
        function check(e) {
          if (matches(e)) e.classList.add('quesel-bg');
        }
        var idle = window.requestIdleCallback
          ? function (f) { window.requestIdleCallback(f, { timeout: 200 }); }
          : function (f) { setTimeout(f, 16); };
        function under(root) {
          check(root);
          // A static snapshot: the old live collection shifted its indices as classes were added.
          var els = root.querySelectorAll('*');
          var i = 0;
          function more() {
            var end = Math.min(i + 300, els.length);
            var hits = [];
            // Read the batch first: writing a class between reads forces a style recalc.
            for (; i < end; i++) {
              var e = els[i];
              if (matches(e)) hits.push(e);
            }
            for (var k = 0; k < hits.length; k++) {
              hits[k].classList.add('quesel-bg');
            }
            if (i < els.length) idle(more);
          }
          more();
        }
        under(document.body);
        var added = [];
        new MutationObserver(function (records) {
          records.forEach(function (r) {
            r.addedNodes.forEach(function (n) {
              if (n.nodeType === 1) added.push(n);
            });
          });
          if (added.length === 0 || added.queued) return;
          added.queued = true;
          setTimeout(function () {
            var batch = added;
            added = [];
            batch.forEach(function (n) {
              if (n.isConnected) under(n);
            });
          }, 300);
        }).observe(document.body, { childList: true, subtree: true });
      }
      if (document.body) start(); else document.addEventListener('DOMContentLoaded', start);
    }
""".trimIndent()
