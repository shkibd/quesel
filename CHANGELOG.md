# Changelog

## 0.1.4 (2026-12-31)

**Upgrade note:** Existing installs keep Classic OCR until you switch via **Settings → Quick setup → Model updates** (new options are marked with a dot). Existing settings are kept.

- **OCR:** Replaced Classic with Quesel OCR on fresh installs. Added slanted, photo, and optional angled text support. Words are directly tappable once the screen is read without entering Text mode.
- **Objects:** Auto object outlines with support for background removal for image search. Configurable colour, glow, thickness, and duration for outlines and circling.
- **Search & audio:** Experimental native results layout (off by default) showing AI Overview, images, and web results inline across providers, plus AI Mode follow-ups. Support for multiple custom web/image search providers, customisable provider icons, and new post-selection actions (web search text, ask AI about image). Added audio search (device playback or mic) sending an audio fingerprint to Shazam after tapping Start.
- **Translation:** Reworked Live Translate (faster, flicker-free, tracks scrolling/zooming, reads only new content). Translation no longer overlays the destination language. Missing languages offer inline downloads (multilingual fallback model or smaller and faster single lang. Bergamot). Sentences with links or footnotes translate whole, and wrapped CJK text joins without stray spaces or mid-sentence line breaks.
- **Overlay & settings:** Multi-selections can be toggled individually with stacked results. Bar arrow now hides controls by default (configurable to open the panel). The trigger strip is invisible by default on fresh installs. Updated panel icons, sliding switches, and compact data-usage indicator. Reworked Quick setup (ready status, model updates/cleanup, main defaults), expanded settings search (services, choices, languages), dedicated Blocklists page, and undo on swiped history entries.
- **Data & permissions:** Added on-demand mic and playback-capture permissions for song search. Cached answers and translations expire from memory on timeout, translator API keys are bound to their saved host (matching AI endpoints), and result page pop-ups are disabled by default.
- **Fixes:** Screenshots failing until app restart, overlay staying over newly opened apps, bubble/pins not returning after unlock, native app text positioning, word selection in Hebrew and Arabic text, DeepL auto-detected language failures, and smaller selection, history, long-screenshot, and translation bugs.

## 0.1.3 (2026-12-12)

- **Overlay:** Pull-up arrow opens the panel (pull down to close, search field stays above keyboard). Added in-panel language picker, circling in Translate mode, selectable translated text with tap-to-compare, exiting Text mode from the panel, and a Quick setup page. Changed defaults to read text on select and Google Lens for image search. Non-overlapping code chips (unopenable codes copy instead). Closing returns to the previous app.
- **Translation & performance:** On-device language detection. Screen translations more closely match original colours, text size, and line spacing, translating lists, menus, and table columns item by item while keeping captions grouped. Untranslated words stay selectable in Translate mode, and loading a second on-device model works again. Faster OCR, translation, language detection, and overlay (no longer blocking long screenshots or Live Translate). Uncompressed native libs reduce installed size.
- **Security & data:** On-device encrypted history, more state cleared on screen off (even without accessibility service), link/code validation refusing backslashes and control characters, decrypted secrets wiped from memory after use, AI endpoint keys cleared on settings reset, safer model downloads/installs, and crash-safe history writes.
- **Fixes:** Edge trigger stopping after a hold, crashes on WebView renderer death, duplicate searches on hardware Enter, and missing text in translation.

## 0.1.2 (2026-12-08)

- **Activation:** Added floating bubble (draggable, tap to capture, long press for actions) and 3 Quick Settings tiles. Exclusion checks now cover all visible windows; captures are blocked over the lock screen, and pins/bubble auto-hide while locked.
- **Overlay & capture:** Multi-selection, floating pins, More menu (Long screenshot, Live translate, Save, Share, History, Settings), floating bar (Translate/Text/Transcribe/configurable screen button), expanded entity detection (dates, times, prices, addresses, etc.), and AI chat via Duck.ai, Ask Brave, and custom endpoints. Added Long screenshot (down, up, or both ways with progress pill and Stop) and on-device Live translate (window capture on Android 14+).
- **Security & experimental:** Endpoint API keys are never sent to another host after a URL change or over plain HTTP. Added a toggle to disable Android's text classifier, and experimental theme matching for search result pages.

## 0.1.1 (2026-12-07)

New fresh-install defaults: floating bar, mode and source switches off, colour glow (Prism, 35%), 45% edge strip (existing settings kept).

## 0.1.0 (2026-12-07)

First public build. Early status, expect rough edges.
