package org.quesel.ui.lens

/**
 * Reads a Google result page, after the picture reading and text helpers of [PAGE_HELPERS]. Google's
 * class names change all the time, so it goes by what has a meaning: roles, headings, and the
 * addresses of links (`/imgres` for a picture and its source page, `udm=` for a tab, the help page
 * of AI Overviews).
 */
internal val GOOGLE_READER = """
      out.page = location.pathname === '/search';
      if (!out.page || !document.body) return out;
      var IMAGE = 'a[href*="/imgres?"]';

      // The tabs: links to the same search with another result type.
      var tab = document.querySelector('[role=list] a[href*="/search?"][href*="udm="]');
      if (tab) tab.closest('[role=list]').querySelectorAll('a').forEach(function (a) {
        var label = lines(a).join(' ');
        var current = a.getAttribute('aria-disabled') === 'true' || a.querySelector('[aria-current=page]') !== null;
        if (label && (current || /\/search\?/.test(a.getAttribute('href')))) out.tabs.push({ label: label, url: current ? '' : a.href, current: current });
      });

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

      // The picture view of a word search has one block per picture, which names its source page.
      if (param(location, 'udm') === '2') document.querySelectorAll('[data-lpage]').forEach(function (b) {
        var img = b.querySelector('img');
        if (!img || !shown(b)) return;
        var link = Array.prototype.find.call(b.querySelectorAll('a[href]'), function (x) { return lines(x).length; });
        var l = link ? lines(link) : [];
        var ratio = (b.querySelector('[style*="aspect-ratio"]') || b).style.aspectRatio.split('/');
        out.items.push({ kind: 'image', url: b.getAttribute('data-lpage'), image: picture(img), w: +ratio[0] || 0, h: +ratio[1] || 0,
          site: l.length > 1 ? l[l.length - 1] : '', title: l[0] || img.alt, extra: '', icon: '' });
      });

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
        // Results name their site first, videos after their title.
        out.items.push({
          kind: 'link', url: a.href, site: (own[0] === title ? own[1] : own[0]) || '', title: title, icon: picture(a.querySelector('img')),
          extra: all.filter(function (x) { return own.indexOf(x) < 0; }).join(' ').slice(0, 400)
        });
      });

      // Its page numbers count results: the link to a later one than this is the next page.
      var at = +param(location, 'start') || 0;
      var further = Array.prototype.find.call(document.querySelectorAll('a[href*="/search?"][href*="start="]'), function (a) { return +param(a, 'start') > at; });
      if (further) out.next = further.href;
"""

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
