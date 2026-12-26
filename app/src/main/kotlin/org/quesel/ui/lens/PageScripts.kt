package org.quesel.ui.lens

import org.quesel.core.net.ResultSite

/** Marks the page being left, so a read that comes before the next page does not take it for the new one. */
internal const val PAGE_OLD = "window.__queselOld = true"

/**
 * The script that reads a result page of [site] into the object [org.quesel.core.net.PageResults]
 * parses. It changes nothing on the page and sends nothing.
 */
internal fun pageReader(site: ResultSite): String = """
    (function () {
      if (window.__queselOld) return { old: true };
      var out = { ready: document.readyState === 'complete', page: true, tabs: [], items: [], overview: null, next: '' };
      if (!document.body) return out;
      // The check some sites run first: the page works on it for a while, then opens the results.
      if (document.querySelector('script[id^=anubis]')) { out.page = false; out.checking = true; return out; }
      $PAGE_HELPERS
      ${bodyOf(site)}
      return out;
    })()
"""

private fun bodyOf(site: ResultSite): String = when (site) {
    ResultSite.GOOGLE -> GOOGLE_READER
    ResultSite.BING -> BING_READER
    ResultSite.YANDEX -> YANDEX_READER
    ResultSite.TINEYE -> TINEYE_READER
    ResultSite.BRAVE -> BRAVE_READER
    // The web engines' lists are alike; test ids and plain class names outlive their generated ones.
    ResultSite.DUCKDUCKGO -> "web('[data-testid=result] a[data-testid=result-title-a]');"
    ResultSite.STARTPAGE -> "web('a[data-testid=gl-title-link]');"
    ResultSite.ECOSIA -> "web('.web-result a.result__link'); next('p');"
    ResultSite.QWANT -> "web('[data-testid=webResult] h2 a, h2 a.external');"
}

/** What every reader uses. */
private const val PAGE_HELPERS = """
      function lines(e) {
        return (e.innerText || '').split('\n').map(function (l) { return l.replace(/\s+/g, ' ').trim(); }).filter(Boolean);
      }
      function param(a, name) {
        try { return new URL(a.href).searchParams.get(name) || ''; } catch (e) { return ''; }
      }
      // A picture the page has yet to load shows a blank dot, with its address beside it, or nothing.
      function picture(e) {
        if (!e) return '';
        var src = e.getAttribute('data-src') || e.currentSrc || e.src || '';
        return /^data:image\/gif/.test(src) && src.length < 200 ? '' : src;
      }
      function shown(e) { return e.getClientRects().length > 0; }
      // The smallest block around [e] that still belongs to it alone: the last one before a second [sel].
      function block(e, sel) {
        var b = e;
        while (b.parentElement && b.parentElement !== document.body && b.parentElement.querySelectorAll(sel).length < 2) b = b.parentElement;
        return b;
      }

      // What the site wrote inside [root], as Markdown, and the source cards in it; [skip] has parts to leave out.
      function written(root, skip) {
        var md = '';
        var sources = [];
        (function walk(n) {
          if (n.nodeType === 3) { md += n.textContent.replace(/\s+/g, ' '); return; }
          if (n.nodeType !== 1 || skip.indexOf(n) >= 0 || /^(SCRIPT|STYLE|SVG|BUTTON|IMG|TEMPLATE|NOSCRIPT)$/i.test(n.tagName) ||
              n.getAttribute('aria-hidden') === 'true') return;
          var css = getComputedStyle(n);
          // A term that opens an explanation is a word of its sentence; every other button is not text.
          if (n.getAttribute('role') === 'button' && (css.display !== 'inline' || n.querySelector('img, svg'))) return;
          if (css.display === 'none' || css.visibility === 'hidden') return;
          // Words for screen readers alone, in a box of one pixel.
          if (css.position === 'absolute' && parseFloat(css.width) <= 1 && parseFloat(css.height) <= 1) return;
          // A source card whose link lies over its text instead of around it: the same source is linked elsewhere.
          var bare = n.querySelector('a[href]');
          if (bare && n !== root && !lines(bare).length && !lines(n).some(function (x) { return x.length > 600; }) && n.querySelectorAll('a[href]').length === 1) return;
          if (n.tagName === 'A' && lines(n).length > 1) {
            var l = lines(n);
            sources.push({ site: l[0], title: l[1], url: n.href, icon: picture(n.querySelector('img')) });
            return;
          }
          if (n.tagName === 'TABLE') {
            md += '\n' + Array.prototype.map.call(n.rows, function (r) {
              return '| ' + Array.prototype.map.call(r.cells, function (c) { return lines(c).join(' ').replace(/\|/g, '/'); }).join(' | ') + ' |';
            }).join('\n') + '\n';
            return;
          }
          var line = !/^(inline|contents)/.test(css.display);
          if (line) md += '\n';
          if (n.tagName === 'LI') md += n.parentElement.tagName === 'OL' ? (Array.prototype.indexOf.call(n.parentElement.children, n) + 1) + '. ' : '- ';
          else if (n.getAttribute('role') === 'heading' || /^H[1-6]$/.test(n.tagName)) md += '### ';
          var strong = /^(B|STRONG|MARK)$/.test(n.tagName) && (n.textContent || '').trim();
          if (strong) md += '**';
          n.childNodes.forEach(walk);
          if (strong) md += '**';
          if (line) md += '\n';
        })(root);
        md = md.split('\n').map(function (l) { return l.trim(); }).filter(function (l) { return l && !/^(-|###|\d+\.)$/.test(l); }).join('\n');
        return { text: md, sources: sources };
      }

      // Web results: [titles] finds the link with each result's title.
      function web(titles) {
        var links = Array.prototype.filter.call(document.querySelectorAll(titles), function (a) { return shown(a) && /^https?:/.test(a.href); });
        links.forEach(function (a) {
          var b = a.closest('article, li, [data-type=web]') || a.parentElement;
          while (b.parentElement && b.parentElement !== document.body && links.length > 1 &&
              !links.some(function (x) { return x !== a && b.parentElement.contains(x); })) b = b.parentElement;
          var title = lines(a.querySelector('h2, h3, .title') || a).join(' ');
          var all = lines(b);
          var at = all.findIndex(function (l) { return title.indexOf(l) === 0; });
          // Its name comes before its address; what stands between that and the title is something to tap.
          var head = all.slice(0, Math.max(at, 0));
          var where = head.findIndex(address);
          var site = (where < 0 ? head : head.slice(0, where)).find(function (l) { return l.length > 2; });
          // Its address is shown with it, also where its link goes through the search site first.
          var named = all.map(function (l) { return (l.match(/^(?:https?:\/\/)?(?:www\.)?((?:[\w-]+\.)+[a-z]{2,})(?=$|[ ›\/])/) || [])[1]; }).filter(Boolean)[0];
          // Short links of the site's own beside a result ("Visit in Anonymous View") are no part of its text.
          var extras = Array.prototype.map.call(b.querySelectorAll('a'), function (x) { return x === a ? '' : lines(x).join(' '); }).filter(function (l) { return l.length < 40; });
          var icon = Array.prototype.find.call(b.querySelectorAll('img'), function (i) { var r = i.getBoundingClientRect(); return r.width > 0 && r.width <= 40; });
          out.items.push({ kind: 'link', url: a.href, site: site || named || a.hostname.replace(/^www\./, ''), title: title, icon: picture(icon),
            extra: all.slice(at + 1).filter(function (l) { return !address(l) && title.indexOf(l) < 0 && extras.indexOf(l) < 0; }).join(' ')
              .replace(/(\d{4})(?=\p{Lu})/u, '$1 · ').slice(0, 300) }); // a date beside the text, with only a gap between them
        });
      }
      // A line that is an address or a path, as results show it above or below their title.
      function address(l) { return /^(https?:\/\/|›|\/)|^[\w-]+(\.[\w-]+)+( ?[›\/].*)?$/.test(l); }

      // The next page is a link to this search with a higher [name].
      function next(name) {
        var at = +param(location, name) || 0;
        var a = Array.prototype.find.call(document.querySelectorAll('a[href*="' + name + '="]'), function (x) {
          return x.hostname === location.hostname && x.pathname === location.pathname && +param(x, name) > at;
        });
        if (a) out.next = a.href;
      }
"""

private const val BING_READER = """
      // The photo searches' views are links to the same search with another vsa=; a word search has none.
      Array.prototype.forEach.call(document.querySelectorAll('#b_results a[href*="vsa="]'), function (a) {
        var label = lines(a).join(' ');
        var current = a.classList.contains('tsel') || param(a, 'vsa') === new URLSearchParams(location.search).get('vsa');
        if (label && param(a, 'vsa') !== '4') out.tabs.push({ label: label, url: current ? '' : a.href, current: current });
      });
      var first = document.querySelector('#b_results a[href*="vsa="]');
      var says = first && Array.prototype.find.call(first.closest('li').querySelectorAll('p'), function (p) { return shown(p) && lines(p).length; });
      if (says) out.overview = { text: lines(says).join('\n'), sources: [], note: '' };
      // A picture's entry carries its data, as JSON; its viewer's address has the size of the original.
      Array.prototype.forEach.call(document.querySelectorAll('a[m*="purl"][href*="thid="]'), function (a) {
        var m;
        try { m = JSON.parse(a.getAttribute('m')); } catch (e) { return; }
        var thumb = 'https://www.bing.com/th/id/' + encodeURIComponent(param(a, 'thid')) + '?w=400&rs=1&qlt=80&pid=3.1';
        out.items.push({ kind: 'image', url: m.purl || '', image: thumb, w: +param(a, 'expw') || 0, h: +param(a, 'exph') || 0,
          site: m.dm || '', title: m.t || '', extra: '', icon: m.favid ? 'https://th.bing.com/th/id/' + encodeURIComponent(m.favid) + '?w=32&h=32&pid=3.1' : '' });
      });
      web('li.b_algo a:has(h2), li.b_algo h2 a');
"""

private const val YANDEX_READER = """
      Array.prototype.forEach.call(document.querySelectorAll('.CbirNavigation-TabsItem'), function (a) {
        var current = a.getAttribute('aria-selected') === 'true' || !a.href;
        out.tabs.push({ label: lines(a).join(' '), url: current ? '' : a.href, current: current });
      });
      // The page is drawn from this data, which has what the page itself loads only while it is scrolled.
      var state = null;
      Array.prototype.forEach.call(document.querySelectorAll('[data-state]'), function (e) {
        if (state || !/^ImagesApp/.test(e.id)) return;
        try { state = JSON.parse(e.getAttribute('data-state')).initialState; } catch (x) { state = null; }
      });
      if (!state) return out;
      function full(url) { return /^\/\//.test(url || '') ? 'https:' + url : (url || ''); }
      function plain(url) { return (url || '').replace(/[?&]utm_medium=organic&utm_source=yandexsmartcamera/, ''); }
      var similar = state.serpList && state.serpList.items;
      if (similar && similar.keys && similar.keys.length) {
        similar.keys.forEach(function (k) {
          var i = similar.entities[k];
          var s = i && i.snippet;
          if (s) out.items.push({ kind: 'image', url: plain(s.url), image: full(i.image), w: i.origWidth || 0, h: i.origHeight || 0,
            site: s.domain || '', title: s.title || i.alt || s.domain || '', extra: '', icon: '' });
        });
        return out;
      }
      // The first page shows each picture once; the list of sites has every page it is on.
      var all = param(location, 'cbir_page') === 'sites';
      var seen = {};
      ((state.cbirSites && state.cbirSites.sites) || []).forEach(function (s) {
        var o = s.originalImage || {};
        var thumb = s.thumb ? s.thumb.url : '';
        if (!all && seen[thumb]) return;
        seen[thumb] = true;
        out.items.push({ kind: 'image', url: plain(s.url), image: thumb && full(thumb) + '&n=13', w: o.width || 0, h: o.height || 0,
          site: s.domain || '', title: s.title || s.domain || '', extra: s.description || '', icon: '' });
      });
"""

private const val TINEYE_READER = """
      // One block per match: the picture, its site, its address there, its size and the day it was found.
      Array.prototype.forEach.call(document.querySelectorAll('img[src*="img.tineye.com/result/"]'), function (img) {
        var b = block(img, 'img[src*="img.tineye.com/result/"]');
        var links = Array.prototype.filter.call(b.querySelectorAll('a[href]'), function (a) { return !/(^|\.)tineye\.com$/.test(a.hostname) && lines(a).length; });
        var words = lines(b);
        if (!links.length || words.indexOf('SPONSORED') >= 0) return;
        var size = words.join(' ').match(/(\d+) x (\d+)/) || [0, 0, 0];
        var day = words.find(function (l) { return /^[A-Z][a-z]{2} \d{1,2}, \d{4}$/.test(l); });
        var name = links[0].pathname.split('/').filter(Boolean).pop() || links[0].hostname;
        try { name = decodeURIComponent(name); } catch (e) { /* not an encoded name: shown as it is */ }
        out.items.push({ kind: 'image', url: links[0].href, image: img.src.replace(/size=\d+/, 'size=300'), w: +size[1], h: +size[2],
          site: lines(links[0])[0], title: name.replace(/\.\w{3,5}$/, '').replace(/[-_+]+/g, ' ').trim(),
          extra: [size[1] ? size[1] + ' × ' + size[2] : '', day || ''].filter(Boolean).join(' · '), icon: '' });
      });
      out.nothing = Array.prototype.some.call(document.querySelectorAll('h2'), function (h) { return /^0 (matches|results)$/.test(lines(h)[0] || ''); });
      if (out.items.length >= 5) {
        var page = new URL(location.href);
        page.searchParams.set('page', (+param(location, 'page') || 1) + 1);
        out.next = page.href;
      }
"""

private const val BRAVE_READER = """
      web('[data-type=web] a:has(.search-snippet-title)');
      next('offset');
      // Its written answer grows on the page; the questions below it come when it is complete.
      var answer = document.querySelector('#llm-snippet .chatllm-content');
      if (answer && shown(answer)) {
        if (document.querySelector('#llm-snippet a.followup')) out.overview = { text: written(answer, []).text, sources: [], note: '' };
        else out.ready = false;
      }
"""
