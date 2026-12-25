package org.quesel.ui.lens

/** Marks the page being left, so a read that comes before the next page does not take it for the new one. */
internal const val GOOGLE_PAGE_OLD = "window.__queselOld = true"

/**
 * Reads a Google result page into the object [org.quesel.core.net.PageResults] parses. It changes
 * nothing on the page and sends nothing. Google's class names change all the time, so it goes by
 * what has a meaning: roles, headings, and the addresses of links (`/imgres` for a picture and its
 * source page, `udm=` for a tab, the help page of AI Overviews).
 */
internal val GOOGLE_PAGE_JS = """
    (function () {
      if (window.__queselOld) return { old: true };
      var out = { ready: document.readyState === 'complete', page: location.pathname === '/search', tabs: [], items: [], overview: null };
      if (!out.page || !document.body) return out;
      var IMAGE = 'a[href*="/imgres?"]';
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

      // The tabs: links to the same search with another result type.
      var tab = document.querySelector('[role=list] a[href*="/search?"][href*="udm="]');
      if (tab) tab.closest('[role=list]').querySelectorAll('a').forEach(function (a) {
        var label = lines(a).join(' ');
        var current = a.getAttribute('aria-disabled') === 'true' || a.querySelector('[aria-current=page]') !== null;
        if (label && (current || /\/search\?/.test(a.getAttribute('href')))) out.tabs.push({ label: label, url: current ? '' : a.href, current: current });
      });

      // What Google wrote inside [root], as Markdown, and the source cards in it; [skip] has parts to leave out.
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

      // AI Mode is a conversation: one answer per turn, empty while it is awaited.
      out.chat = /[?&]udm=50(&|$)/.test(location.search);
      if (out.chat) {
        out.answers = Array.prototype.map.call(document.querySelectorAll('[role=main] [data-container-id="main-col"]'), function (c) {
          var turn = c.parentElement;
          while (turn.parentElement && !turn.querySelector('h3')) turn = turn.parentElement;
          var learn = c.querySelector('a[href*="support.google.com"]'); // ends the caution below the answer
          var said = written(c, learn ? [learn.parentElement] : []);
          return { title: lines(turn.querySelector('h3') || turn)[0] || '', text: said.text, sources: said.sources,
            note: learn && shown(learn) ? lines(learn.parentElement).join(' ').replace(lines(learn).join(' '), '').trim() : '' };
        });
        return out;
      }

      // The AI Overview is found by its help link, which has the same address in every language.
      var help = document.querySelector('a[href*="support.google.com/websearch"][href*="ai_overviews"]');
      var over = null;
      if (help && shown(help)) {
        over = help;
        while (over.parentElement && over.parentElement !== document.body && !over.querySelector('[role=heading]')) over = over.parentElement;
        if (over.querySelector(IMAGE) || !over.querySelector('[role=heading]')) over = null;
      }
      if (over) {
        var head = over.querySelector('[role=heading]');
        var note = help.parentElement;
        // The first heading is the overview's own title, which the app has too, or already part of what it says.
        var before = document.createRange();
        before.setStart(over, 0);
        before.setEndBefore(head);
        var says = written(over, before.toString().trim() ? [note] : [head, note]);
        if (says.text) out.overview = { text: says.text, sources: says.sources,
          note: lines(note).join(' ').replace(lines(help).join(' '), '').trim() };
      }

      // Results in page order: pictures with their source page, and links with a heading.
      document.querySelectorAll('a[href]').forEach(function (a) {
        if (over && over.contains(a)) return;
        if (a.matches(IMAGE)) {
          var card = block(a, IMAGE);
          if (!shown(card)) return;
          var link = Array.prototype.find.call(card.querySelectorAll('a[href]'), function (x) { return !x.matches(IMAGE) && lines(x).length; });
          var l = lines(link || card);
          var img = a.querySelector('img');
          out.items.push({
            kind: 'image', url: param(a, 'imgrefurl'), image: picture(img), w: +param(a, 'w') || 0, h: +param(a, 'h') || 0,
            site: l.length > 1 ? l[0] : '', title: l.length > 1 ? l[1] : (l[0] || ''), extra: l.slice(2).join(' '),
            icon: link ? picture(link.querySelector('img')) : ''
          });
          return;
        }
        var h = a.querySelector('[role=heading], h3');
        if (!h || !shown(a) || !/^https?:/.test(a.href)) return;
        var all = lines(block(a, 'a [role=heading], a h3'));
        var own = lines(a);
        var label = a.parentElement.querySelector('h1, h2'); // "Web results", for screen readers
        if (label) own = own.concat(lines(label));
        var title = lines(h).join(' ');
        if (!title) return;
        out.items.push({
          kind: 'link', url: a.href, site: own[0] === title ? '' : own[0], title: title, icon: picture(a.querySelector('img')),
          extra: all.filter(function (x) { return own.indexOf(x) < 0; }).join(' ').slice(0, 400)
        });
      });
      return out;
    })()
""".trimIndent()


/**
 * Asks [question], a quoted JavaScript string, in the open AI Mode conversation, as typing it into
 * the page's field and pressing its send button would. False when the page has no such field, or
 * asks something itself first: its cookie dialog lets nothing be sent before it is answered.
 */
internal fun googleAskJs(question: String) = """
    (function () {
      var field = Array.prototype.find.call(document.querySelectorAll('textarea[placeholder]'), function (e) { return e.getClientRects().length > 0; });
      var asks = Array.prototype.some.call(document.querySelectorAll('[role=dialog][aria-modal=true]'), function (e) { return e.getClientRects().length > 0; });
      if (!field || asks) return false;
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value').set.call(field, $question);
      field.dispatchEvent(new Event('input', { bubbles: true }));
      // The button appears once the page has seen the words.
      var tries = 0;
      (function send() {
        var button = document.querySelector('[data-xid="input-plate-send-button"]');
        if (button && button.getClientRects().length > 0 && !button.disabled) button.click();
        else if (tries++ < 20) setTimeout(send, 100);
      })();
      return true;
    })()
""".trimIndent()
