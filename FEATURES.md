# Quesel features and settings

Quesel freezes the screen so you can select anything on it and read, translate, scan or search
that. This page lists every user-facing feature and every setting. The order follows the settings
screens: Activation, Overlay, Appearance, On-device models, Search, History, Translation, AI
assistant, Network and privacy, and Backup and reset. Features that have no settings of their own
are described with the settings that affect them.

## Contents

- [Activation](#activation)
- [Overlay and selection](#overlay-and-selection)
- [Appearance](#appearance)
- [Text recognition and on-device models](#text-recognition-and-on-device-models)
- [Web search](#web-search)
- [Image search](#image-search)
- [History](#history)
- [Translation](#translation)
- [AI assistant](#ai-assistant)
- [Capture modes and pins](#capture-modes-and-pins)
- [Network and privacy](#network-and-privacy)
- [Backup and reset](#backup-and-reset)
- [About Quesel](#about-quesel)

## Activation

Quesel has no launcher screen of its own. The settings app is the launcher entry; the features run
in the overlay. A capture can start from a screen-edge trigger, the floating bubble, a Quick
Settings tile or the system assistant gesture.

### Setup

The first row (titled **Setup** in the layout, shown as **Turn on Quesel** when not set up and
**Ready** when it is) opens the Android accessibility settings. Once the accessibility service is
on, or Quesel is the default digital assistant, the row is titled **Ready** and its summary says
which path is available. The accessibility service is needed for screen-edge triggers, the
floating bubble, Quick Settings tiles, long screenshots, live translation and pins. The assistant
gesture does not need it because Android supplies the screenshot.

### Screen-edge triggers

Each trigger is a strip on one screen edge. A long press, a double tap or an inward swipe on the
strip opens the overlay. Triggers are independent: each has its own edge, gesture, size, position
and start mode. **Add a trigger** asks for an edge (Bottom, Top, Left or Right) and adds a new
strip. Every trigger is listed under **Screen-edge triggers** as **Trigger 1**, **Trigger 2**, and
so on.

| Setting | Choices | Default |
|---|---|---|
| **On** | on, off | on |
| **Edge** | Bottom, Top, Left, Right | Bottom |
| **Gesture** | Long press, Double tap, Swipe in from the edge | Long press |
| **Open in** | The overlay's start mode, Select (circle to search), Select text, Translate screen | The overlay's start mode |
| **Length (of the edge)** | 10–100% of the edge | 45% |
| **Thickness** | 8–64 dp | 20 dp |
| **Offset from the centre (of the edge)** | -50–50% | 0% |
| **Hold duration** | 150–1500 ms, steps of 50 ms | 450 ms |
| **Open the overlay** | As soon as the hold is recognised, When the finger is lifted | As soon as the hold is recognised |
| **Show the strip** | on, off | on |
| **Pass short taps through** | on, off | on |
| **Haptic feedback** | on, off | on |
| **Remove this trigger** | action | — |

**Hold duration** and **Open the overlay** apply to the Long press gesture. **Show the strip** off
leaves an invisible but active strip. **Pass short taps through** sends taps on the strip to the app
underneath; with a double-tap trigger the tap is passed after the double-tap wait. A swipe trigger
on the left or right edge also asks Android to keep that strip out of the system back gesture.
**Haptic feedback** gives a short tick when the trigger fires.

**Excluded apps** opens a searchable list of installed apps. In a chosen app the triggers and the
bubble stay inactive, captures are refused, live translation stops, and history does not record
the screen. The exclusion is checked for the focused window and for other visible app windows,
including split screen.

### Floating bubble

The bubble is a round button drawn by the accessibility service. Drag it anywhere; on release it
snaps to a side. A tap captures the screen in the start mode. A long press opens a menu with the
distinct actions configured for **Quesel 1**, **Quesel 2** and **Quesel 3**. Dropping the bubble on
the dismiss target at the bottom turns the setting off. The bubble hides while the overlay is
open, in excluded apps, and in landscape when **Hide in landscape** is on.

| Setting | Choices | Default |
|---|---|---|
| **Show the bubble** | on, off | off |
| **Bubble style** | Quesel overlay (no extra permission), Android bubble | Quesel overlay (no extra permission) |
| **Size** | 40–80 dp, steps of 4 dp | 56 dp |
| **Opacity** | 25–100%, steps of 5% | 90% |
| **Hide in landscape** | on, off | on |
| **System bubble settings** | action, shown for the Android bubble | — |

The Android bubble is a platform conversation bubble and needs the notification permission on
Android 13 and newer. If the permission is refused, Quesel keeps its overlay bubble.
**System bubble settings** explains the platform state and opens the system bubble settings for
Quesel.

### Quick Settings tiles

Three tiles are available: **Quesel 1**, **Quesel 2** and **Quesel 3**. Each has one action.

| Setting | Choices | Default |
|---|---|---|
| **Quesel 1** | Select (circle to search), Select text, Translate screen | Select (circle to search) |
| **Quesel 2** | Select (circle to search), Select text, Translate screen | Select text |
| **Quesel 3** | Select (circle to search), Select text, Translate screen | Translate screen |

A tile tap collapses the notification shade and captures the screen in the chosen mode. If the
accessibility service is off, Quesel opens the Activation settings and explains what to turn on.

### Use as digital assistant

**Use as digital assistant** opens the system's voice input settings, where Quesel can be chosen as
the default assistant. The assistant gesture then starts Quesel with a screenshot supplied by
Android. If the assistant is set not to use screenshots, Quesel falls back to the accessibility
service when it is on, or explains what to enable.

## Overlay and selection

The overlay shows a frozen screenshot of the screen at the moment of capture. A circle, a scribble
or a tap makes a selection. The selection has corner handles for resizing. **Select more** appends
another area; up to four areas can be selected, each with its own tab, text, codes and results.
The search field at the bottom searches the web. With a selected region and words in the field,
it performs an image search refined with those words. Back closes an open result page first, then
leaves the selection or mode, then closes the overlay.

### Modes

- **Select (circle to search)** is the normal mode: circle, scribble or tap a region.
- **Select text** makes every word on screen selectable. Tap or drag over words; the handles adjust
  the range. The floating text bar offers Copy, Search, Translate, Share and Select all, plus an
  action for a detected link, address, date, price or other item.
- **Translate screen** reads the screen, translates it and draws the translation over the original
  text. Tap the screen to compare with the original.

The top row has **Close**, **Settings** (when enabled), **More**, the Text / Translate switch and
the On device / Online switch. The **More** menu contains **Long screenshot** and **Live
translate** when the accessibility service is running, then **Save**, **Share** and **History**.

### Selection actions

The chips under a selection follow the order set in **Action order**. Only actions that apply are
shown. The actions are **Search image**, **AI chat**, **Copy text**, **Read text**, **Translate**,
**Search text**, **Save** and **Share**. The small toolbar above the selection has **Pin** and
**Select more**.

**Pin** keeps a small copy of the selection above other apps (see [Capture modes and
pins](#capture-modes-and-pins)). **Save** writes the selection, or the whole screen when nothing
is selected, as a PNG to Pictures/Quesel. **Share** sends a JPEG through the system share sheet;
the bytes are served from memory and dropped after two minutes. Neither action needs a storage
permission.

### Overlay settings

| Setting | Choices | Default |
|---|---|---|
| **When activated** | Select (circle to search), Select text, Translate screen | Select (circle to search) |
| **Text / Translate switch** | on, off | off |
| **On device / Online switch** | on, off | off |
| **After selecting a region** | Read the text, Read and translate the text, Search the image, Nothing (choose an action) | Read the text |
| **Screen button in the search bar** | Search the screen image, Transcribe the screen, Translate the screen, Ask an AI chat about the screen | Search the screen image |
| **Action order** | drag to reorder the eight actions | Search image, AI chat, Copy text, Read text, Translate, Search text, Save, Share |
| **Panel style** | Bottom panel, Floating bar | Floating bar |
| **Show the panel when opened** | on, off | on |
| **Close button** | on, off | on |
| **Settings button in the overlay** | on, off | off |
| **Haptic feedback** | on, off | on |
| **Search results open at** | Half height (pull up for more), Full height | Half height (pull up for more) |

**When activated** is the start mode used by a capture that does not name another mode.
**Text / Translate switch** shows the mode switch at the top. **On device / Online switch** chooses
per use whether text recognition and translation use the configured online services instead of the
on-device path. With the switch off, on-device recognition and the translators configured under
Translation are used.

**After selecting a region** decides what runs immediately after a selection. **Nothing (choose an
action)** only shows the action chips. QR and barcode scanning is still attempted alongside the
text read in the other actions; the automatic whole-screen scan is separate. **Screen button in the
search bar** changes the button at the right of the search field; the default searches the whole
screen as an image.

**Panel style** chooses a bottom panel or a floating bar that grows into the panel when needed.
**Show the panel when opened** off leaves the bottom of the screen clear until something is
selected or a mode is picked. **Close button** off leaves the back gesture as the only way to
close the overlay. **Settings button in the overlay** adds a gear that opens Quesel's settings and
closes the overlay. **Haptic feedback** covers ticks for opening, lasso start and finish, snapping
a selection and crossing a word; it follows the system touch feedback setting. **Search results
open at** sets the height of in-app results; in a browser, the Custom Tab opens at half height when
Half height is chosen and the browser supports it.

### On-device analysis settings

| Setting | Choices | Default |
|---|---|---|
| **Use the apps' own text** | on, off | on |
| **Read the screen in advance** | on, off | on |
| **Smart selection on tap** | on, off | on |
| **Find QR codes and barcodes** | on, off | on |

**Use the apps' own text** takes the text the app on screen exposes to accessibility services at
the moment of capture. It is exact and instant, stays on the device, and text inside pictures is
still read with OCR. **Read the screen in advance** recognises the whole screen on device as soon
as the overlay opens, so text, translation and selections answer sooner; it uses extra battery on
each capture. **Smart selection on tap** selects the object under the finger (a product, plant,
face or picture) instead of a fixed square, falling back to the square when nothing is found; the
object model is a one-time download. **Find QR codes and barcodes** scans the frozen screen on
device as soon as it opens and outlines the codes it finds.

### Codes and detected details

The automatic scan finds QR codes and the common barcode formats (QR Code, Data Matrix, Aztec,
PDF417, EAN-13, EAN-8, UPC-A, UPC-E, Code 128, Code 39 and ITF). A found code is outlined on the
screen; tapping its preview opens a card with the decoded text, actions for opening the payload
(a link, e-mail, phone number, Wi-Fi settings and so on) and **Copy**.

Text results also get action chips for detected details: links, e-mail addresses, phone numbers,
addresses, dates and prices. A link, number or address in the text selection adds the same action
to the floating text bar.

## Appearance

### Theme

| Setting | Choices | Default |
|---|---|---|
| **Light or dark** | Follow the system, Light, Dark | Follow the system |
| **Accent colour** | Wallpaper colours (Android 12+), Quesel purple, Blue, Teal, Green, Amber, Red, Pink, Custom | Wallpaper colours (Android 12+) |
| **Custom accent colour** | colour picker, shown for Custom | #3F51B5 |
| **Background** | From the theme, Custom colour | From the theme |
| **Background colour** | colour picker, shown for Custom colour | #101418 |
| **Pure black (AMOLED)** | on, off | off |
| **Match search pages to the theme (experimental)** | on, off | off |

**Light or dark** sets the app theme. **Accent colour** seeds Material's dynamic colour scheme;
the generated scheme needs Android 12 or newer, and Android 11 keeps Quesel's default purple.
**Custom accent colour** opens the colour picker when Custom is chosen. **Background** can replace
the theme background with one colour; with a custom background, light or dark text is chosen from
the background's luminance, and **Light or dark** and **Pure black (AMOLED)** are disabled.
**Pure black (AMOLED)** uses black instead of dark grey in the dark theme. **Match search pages to
the theme (experimental)** repaints the background of search and AI chat pages in the panel with
the app's colour; only the look changes, and some sites may look odd.

### Overlay appearance

| Setting | Choices | Default |
|---|---|---|
| **Option style** | Chips, Compact text (Text \| Translate \| …) | Chips |
| **Animations** | on, off | on |
| **While text is being read** | Nothing, A scan down the screen, A soft light around the edge | A soft light around the edge |

**Option style** chooses chips or compact text for the overlay's actions. **Animations** controls
opening, closing and panel animations; the system animation speed still applies. **While text is
being read** is the effect shown in Text mode while the screen is still being read.

### Filter over the captured screen

| Setting | Choices | Default |
|---|---|---|
| **Filter** | None, Colour glow, Dim, Greyscale, Sepia, Warm, Cool, High contrast, Inverted, Colour tint | Colour glow |
| **Glow colours** | Prism, Aurora, Sunset, Ocean, Forest, Candy, Custom | Prism |
| **First colour** | colour picker, shown for Custom glow colours | #5B8DEF |
| **Second colour** | colour picker, shown for Custom glow colours | #E2557B |
| **Third colour** | colour picker, shown for Custom glow colours | #F4B740 |
| **Dim colour** | colour picker, shown for Dim | #000000 |
| **Sepia tone** | colour picker, shown for Sepia | #A0784A |
| **Warm colour** | colour picker, shown for Warm | #FFB46B |
| **Cool colour** | colour picker, shown for Cool | #9EC5FF |
| **Tint colour** | colour picker, shown for Colour tint | #FF9800 |
| **Filter strength** | 0–100%, steps of 5% | 35% |
| **Brightness** | 30–150%, steps of 5% | 100% |
| **Grain** | 0–100%, steps of 5% | 35% |

The filter changes only how the frozen screen looks in the overlay. Text recognition, codes,
saving and searches use the original pixels. **Glow colours** is shown for Colour glow; the three
colour rows are shown when Custom is chosen there. The single colour rows are shown for their own
filter. **Filter strength** and **Grain** are hidden for None. **Grain** adds film grain over the
filter.

## Text recognition and on-device models

Text recognition is experimental: expect misreadings, especially with mixed scripts. Recognition
runs on device with PP-OCRv5 and PP-OCRv6 models on ncnn. The detector finds lines, each enabled
script recognizer reads them, and the most confident reading per line wins. Scripts can be mixed
on one screen without choosing a language. When **Use the apps' own text** is on, that text is used
where available and OCR reads the rest, including text inside pictures. Long screenshots are
always read on device.

The optional online path uses Google Cloud Vision when the **On device / Online switch** is on,
the switch is visible, and a Google Cloud API key with the Vision API is configured. The
recognition upload is a JPEG of the whole screen or the selection, longest side 1600 px and quality
90. A long screenshot is not sent to the online service.

### Text recognition page

The **On-device models** page has four entries: **Text recognition**, **Translation languages**,
**Any language → English (Opus-MT)** and **General**. **Text recognition** contains these settings.

| Setting | Choices | Default |
|---|---|---|
| **Text recognition speed** | Fast, Balanced, Accurate | Balanced |
| **Scripts to recognize** | Latin script: English, Polish, German, French, Spanish, Italian, Czech, Turkish, … (32 languages); Chinese, Japanese + English; Cyrillic: Russian, Ukrainian, Belarusian + English; Korean + English; Arabic, Persian, Urdu; Greek + English; Thai + English; Hindi, Marathi, Nepali (Devanagari) (multi-select) | Latin script |

**Text recognition speed**:

- **Fast** uses PP-OCRv6 tiny detection and recognition. It is about three times faster than
  Balanced, with about twice the errors; Japanese is not supported.
- **Balanced** uses PP-OCRv5 mobile detection and the script recognizers. This is the default.
- **Accurate** uses PP-OCRv5 detection and the PP-OCRv6 small recognizer. It is the most accurate
  and 1.2–1.4 times slower than Balanced, and covers Japanese.

**Scripts to recognize** enables the PP-OCRv5 script models. Each enabled script needs its pack.
The offered scripts are the pack titles: Latin script (32 languages), Chinese, Japanese + English,
Cyrillic (Russian, Ukrainian, Belarusian) + English, Korean + English, Arabic, Persian, Urdu, Greek
+ English, Thai + English, and Hindi, Marathi, Nepali (Devanagari).

The page also lists each script pack as a row, the PP-OCRv6 speed models (tiny detection, tiny
Latin and Chinese, small Latin and Chinese), and the PP-OCRv5 mobile detection model. A row shows
whether the pack is installed, its size, and a download or remove action. Downloads start only
from a tap; a running download can be cancelled and resumes later. Files are checked against
pinned SHA-256 hashes before they are used and are stored in app-private storage.

### Translation models

**Translation languages** lists the Firefox Translations (Bergamot) packs. There are 114 pairs
covering 57 languages to and from English; other pairs go through English. Installed packs are
listed first, then the available ones. Each row downloads or removes one pair. The page shows the
installed count and size.

**Any language → English (Opus-MT)** is the optional fallback for languages without a Firefox
Translations model. It contains the downloadable ONNX Runtime engine and the multilingual
Opus-MT model. The ONNX Runtime entry is fetched from Maven Central, verified by SHA-256, and used
only for these models; text recognition and Firefox Translations have their own built-in engines.

| Setting | Choices | Default |
|---|---|---|
| **Translation acceleration** | CPU (default), XNNPACK (optimized CPU kernels), NNAPI (NPU/GPU where supported) | CPU (default) |

Changing **Translation acceleration** unloads the loaded models.

### General model settings

| Setting | Choices | Default |
|---|---|---|
| **Threads** | Automatic, 1 (lowest power), 2, 4 | Automatic |
| **Free model memory after idle (s)** | 5–600 seconds, steps of 5 | 60 seconds |
| **Benchmark** | action | — |

**Threads** sets the inference thread count; changing it unloads the models. **Free model memory
after idle (s)** is how long loaded models stay in memory after the last use. **Benchmark**
measures on-device latency and memory with synthetic content and shows the result in its summary.
The page also lists the object-selection model (PP-PicoDet, Apache-2.0) used by **Smart selection
on tap**.

The **On-device models** overview shows the number of installed packs, the space used, how many
models are in memory, and a summary of each page. Models are stored in app-private storage that is
excluded from Android backups. Removing a pack is done from its row.

## Web search

Web search opens the chosen provider with the query. The result page can be shown inside the
overlay in a locked-down WebView, or in the default browser as a Custom Tab. In the overlay the
provider row lets you switch to another provider in the row; the query stays the same. A selection
search sends the selected text; the search field can also search the selected image with words.

### Web search settings

| Setting | Choices | Default |
|---|---|---|
| **Web search** | DuckDuckGo, Google, Bing, Startpage, Brave Search, Ecosia, Qwant, SearXNG, Custom | DuckDuckGo |
| **Custom search URL** | text; use `%s` for the query | empty |
| **SearXNG instance** | base URL, for example `https://searx.example.org` | empty |
| **Show results in the app** | on, off | off |

**Custom search URL** is used by the Custom provider and must contain `%s`; without a valid
template the provider falls back to DuckDuckGo. **SearXNG instance** is used by the SearXNG
provider and by **Show results in the app**. **Show results in the app** fetches only the JSON
result list from the configured SearXNG instance (15 results, safe search on) and shows the
results as cards; it needs a SearXNG URL. If it is off, the provider's own page is shown in the
overlay or the browser.

### Result pages, blocklists and cookies

| Setting | Choices | Default |
|---|---|---|
| **Show result pages** | In the overlay, In the browser (Custom Tab; half height in Chrome-based browsers) | In the overlay |
| **Block ads and trackers** | on, off | on |
| **Add a preset list** | opens the preset list page | — |
| **Your blocklist URLs** | one URL per line | empty |
| **Extra hosts to block** | one host or rule per line | empty |
| **Update lists** | action | — |
| **Remember search site choices** | on, off | on |
| **Clear search site data** | action | — |

**Show result pages** chooses the in-app WebView or the browser. **Block ads and trackers** applies
to in-app result pages only. It uses a built-in list of ad, analytics and tracking hosts plus the
user's lists. **Add a preset list** offers StevenBlack unified hosts (ads, trackers and malware,
hosts-file format, about 80,000 entries), HaGeZi Light (basic ads, trackers and telemetry,
`||host^` rules), HaGeZi Multi Pro (extended ads, trackers, malware and scams, `||host^` rules) and
OISD small (small ads and tracking list, plain domains). Tapping a preset adds its URL and
downloads that list. **Your blocklist URLs** accepts hosts files (`0.0.0.0 host`), one host per line
and Adblock rules of the form `||host^`; other lines are ignored. Lists download only with **Update
lists** or when a preset is added, and use the Model downloads network rule. **Extra hosts to
block** accepts the same formats and keeps the entries in the settings.

**Remember search site choices** keeps first-party cookies and site storage of the in-app result
pages, so a consent choice made once is not asked again. With it off, the cookies and site storage
are cleared when the overlay closes. **Clear search site data** deletes the cookies and site
storage of the in-app result pages immediately.

Web search sends the query to the chosen provider. SearXNG receives the query at the configured
instance. In-app pages load provider content in the WebView; blocked hosts are not requested.
Links to other sites open in the default browser.

## Image search

Image search uploads the selected image to a reverse image search provider and shows that
provider's own result page. It runs from an image search action: the **Search image** chip, the
screen button when it is set to image search, or **After selecting a region** set to Search the
image. The upload is the cropped selection, downscaled to the size set below and re-encoded as JPEG
without EXIF or other metadata. With several selected areas, the areas are combined into one
image. Words in the search field are passed to Google Lens, Bing and Yandex where those providers
support a query; TinEye and custom endpoints do not take words.

### Image search settings

| Setting | Choices | Default |
|---|---|---|
| **Image search** | Bing Visual Search, Yandex Images, TinEye, Google Lens, Custom | Bing Visual Search |
| **Provider order** | drag to reorder the five providers | Google Lens, Bing Visual Search, Yandex Images, TinEye, Custom |
| **If the upload fails, try the next provider in the order** | on, off | off |
| **Custom image search endpoint** | multipart POST URL that answers with a redirect | empty |
| **Custom endpoint file field** | field name for the image file | image |
| **Uploaded image size (longest side)** | 256–2048 px, steps of 64 px | 1024 px |
| **Uploaded JPEG quality** | 40–95%, steps of 1% | 80% |

**If the upload fails, try the next provider in the order** tries only the provider after the
chosen one, and only when you did not pick a provider chip for this search. **Custom image search
endpoint** must answer the multipart POST with a redirect to the result page; **Custom endpoint
file field** is the form field used for the image. If Google answers with a consent page, the page
is shown; after you answer it, the upload is retried with the same provider.

The upload goes to the chosen provider: Google Lens, Bing, Yandex, TinEye or the custom endpoint.
The selection leaves the device only for this action. The result page then loads from the provider
in the in-app WebView or in the browser, per **Show result pages**. The image search also appears in
[History](#history).

## History

Quesel keeps a local history of searches, translations, image searches, AI chats and opened codes.
The **Search history** row in Settings opens the local history. It is stored in app-private storage
that is excluded from Android backups and from the settings export. Entries are grouped by day in
the **History** screen. Search the list with the toolbar search; tap an entry to open its result page again (in the overlay or browser, per the settings)
or to copy a translation; long-press or swipe an entry to delete it. The toolbar also has clear
history and a shortcut to the history settings.

### History settings

| Setting | Choices | Default |
|---|---|---|
| **Keep history** | on, off | on |
| **Save thumbnails of selections** | on, off | off |
| **Delete history older than** | Never, 1 day, 7 days, 30 days, 90 days | 30 days |
| **Clear history** | action | — |

**Keep history** records those actions on this device only; nothing is sent anywhere. Turning it
off asks whether to delete what is already saved. **Save thumbnails of selections** keeps a small
JPEG of the selected area with each entry in app-private storage; with it off only text is kept.
**Delete history older than** removes older entries automatically; the default is 30 days, and
Never disables age-based deletion. The history also has an entry limit of 1000. **Clear
history** deletes every entry and thumbnail and clears the in-memory result and translation caches. The history is excluded from backups and from the settings export. Screens
from excluded apps are not recorded, and when an exclusion list is in use, a screen whose app is
unknown is not recorded either.

## Translation

Translation can translate a selection, a text selection, the whole screen, or run live over other
apps. On-device translation uses the Firefox Translations models (57 languages to and from
English); other language pairs pivot through English. The optional Opus-MT model translates any
language to English. Online translators can be chosen per use with the **Translate with** chips,
or set as the default. **Translate screen** draws each translated block over the original text in
the same position; tap the screen to compare with the original. The language picker has **From**
and **To** lists; the target is remembered and the source applies to the current overlay only.
Automatic source detection works per text, so mixed-language screens are handled.

### Translation settings

| Setting | Choices | Default |
|---|---|---|
| **Translate into** | English, Polish, German, French, Spanish, Italian, Dutch, Russian, Ukrainian, Czech, Chinese, Arabic, Finnish, Swedish, Danish, Hungarian, Indonesian, Vietnamese, Hindi, Romanian, Japanese, Korean, Turkish | the device language, or English when unknown |
| **Translator** | On device, DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate, AI assistant | On device |
| **Translator fallback** | None, On device, DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate, AI assistant | None |

The **Translate into** list is the settings list. The overlay's language picker offers the
languages of the installed or catalogued Firefox Translations packs for the local engine, and the
platform's language list for cloud engines; a cloud engine reports an unsupported pair itself.
**On device** uses the Firefox Translations models, and the Opus-MT model for languages they do
not cover. **Translator** is the first engine tried. **Translator fallback** is tried when the first one
fails; with None there is no fallback. Choosing an engine from the **Translate with** chips uses
that engine for the current text without the configured fallback.

### Online translators

| Setting | Notes |
|---|---|
| **LibreTranslate URL** | Self-hosted or public instance, for example `https://libretranslate.example.org`. |
| **LibreTranslate API key** | Optional key for the instance. |
| **DeepL API key** | Free plan: 500,000 characters a month. |
| **Google Cloud API key** | Enable Cloud Translation (500,000 characters a month free) and, for online text recognition, Cloud Vision (1,000 images a month free) on the key. |
| **Microsoft Translator key** | Free tier: 2 million characters a month (Azure AI Translator). |
| **Microsoft Translator region** | The resource's region, for example `westeurope`; leave empty for global resources. |

API keys are stored encrypted with a non-exportable Android Keystore key and are never written to
the settings export. The key rows show whether a key is stored.

Online translation sends the text to the chosen service: DeepL, Google Cloud Translation,
Microsoft Translator, LibreTranslate or the AI endpoint. The fallback can also send the text.
**Google Translate (web)** opens Google Translate's page in the result panel with the text in the
page URL; this is a web page, not an API call. **Google Lens** opens an image search of the
screen. With on-device translation selected, text, models and results stay on the device.

## AI assistant

Quesel can ask an OpenAI-compatible model about a selection or the whole screen, or hand the
selection to a web AI chat. Custom endpoints are OpenAI-compatible services with a base URL, a
model and an optional key. The web chats are Duck.ai and Ask Brave: they have no API, so the
selection is put into the page's own upload field and the question into its own box, and the page's
own send button is pressed. If sending would accept the site's terms, Quesel fills in the box and
leaves the press to you. The answer from a custom endpoint is shown as a Markdown card. AI chat
uses the selection, or the whole screen when opened from the screen button, and records the chat
in the history.

### AI settings

| Setting | Notes | Default |
|---|---|---|
| **Endpoints** | Opens the endpoint list; add, edit or delete services | none |
| **AI chat order** | Drag to reorder Duck.ai, Ask Brave and the custom endpoints | Duck.ai, Ask Brave |
| **Default question** | Sent with the selection when the search bar is empty | What is this? |

**Endpoints** opens a page listing the configured services. **Add endpoint** asks for a name, a
base URL (for example `https://host/v1`), a model and an optional API key. The app calls
`<base URL>/chat/completions` and sends the images as base64 JPEG data URLs. The URL must be HTTPS,
or plain HTTP only on a local network. Editing an endpoint can replace or remove its stored key;
deleting an endpoint deletes its key too. An endpoint without a model cannot be used.

**AI chat order** sets the provider order. The first provider answers when you tap **AI chat**; the
others can be picked in the panel. **Default question** is used when the search field is empty.
The AI assistant can also be chosen as the translation engine; it then uses the first custom
endpoint in the chat order.

AI chats send the selected image or images and the question to the chosen service: Duck.ai, Ask
Brave or the custom endpoint. The web chat pages are shown in the in-app WebView. Terms and consent
dialogs are left for you. No AI request is made unless you choose an AI action or set AI as the
translator; the network policy **AI assistant and chats** applies.

## Capture modes and pins

### Long screenshot

**More → Long screenshot** starts a scrolling capture. Quesel swipes the app up by about 70% of
the screen, waits for the list to settle, takes another frame and stitches the frames in memory.
It stops at the end of the scroll (two identical frames), after 12 frames, when you tap **Stop**,
when the app on screen changes, when a secure or excluded window appears, or when the
accessibility service stops. The stitched image opens in the normal overlay. Nothing is written to
disk during the capture. The accessibility service is required.

### Live translation

**More → Live translate** translates the screen continuously and draws the translation over the
app in a transparent, non-touchable accessibility overlay. It uses on-device text recognition and
on-device translation only. The floating control has a language picker and a close button. It
stops after ten minutes, when the screen turns off, when an excluded app is shown, when the
accessibility service restarts, or when you close it. On Android 14 and newer it captures the
active app window about every 1.5 seconds; on older versions it takes a whole-display shot after
the app reports a change, so the translations do not blink while the screen stands still. Frames
and translations stay in memory. The accessibility service and the on-device OCR and translation
models are required.

### Pins

**Pin** in the selection toolbar keeps a small copy of the selection above other apps. Up to five
pins can exist. Drag a pin to move it, pinch it or drag its bottom-right grip to resize it,
long-press it to dim it, and use its close button to remove it. Pins live in memory only and are
cleared when the accessibility service stops or is turned off. They are hidden during captures and
while the system assistant takes its screenshot. The accessibility service is required.

### Bubble, tiles and assistant

The floating bubble, Quick Settings tiles and the assistant gesture are described under
[Activation](#activation). Captures made through the accessibility service share the same screenshot
and exclusion checks; the assistant path uses the screenshot Android supplies, or falls back to the
service.

## Network and privacy

### Network settings

| Setting | Choices | Default |
|---|---|---|
| **Offline mode** | on, off | off |
| **Web search** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Image search uploads** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Online text recognition** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Online translation** | Allowed, Unmetered networks only, Blocked | Allowed |
| **AI assistant and chats** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Model downloads** | Allowed, Unmetered networks only, Blocked | Unmetered networks only |
| **Keep results in memory** | 0–240 minutes, steps of 5 | 30 minutes |
| **Data used** | tap to reset the counters | — |

**Offline mode** blocks every request the app could make, including model and blocklist downloads.
The per-feature rows apply their own rule before any connection is opened. **Model downloads**
also covers blocklist downloads and the optional ONNX Runtime. **Keep results in memory** reuses
identical in-memory answers for web, image and AI results and for translations; 0 disables the
cache.
**Data used** shows sent and received bytes, including model downloads, and tapping it resets the
counters.

### What stays on the device

- Screenshots are held in memory and discarded when the overlay closes. The exceptions are the
  optional history thumbnails, an explicit **Save** to Pictures/Quesel, **Share**, which serves the
  JPEG from memory and drops it after two minutes, and pins, which stay in memory until the
  accessibility service stops.
- Text recognition and on-device translation run on the device. The apps' own text is read only at
  capture time and is not kept.
- The history is local and is excluded from Android backups and from the settings export.
- API keys are encrypted with a non-exportable Android Keystore key.
- Models and the ONNX Runtime are downloaded only after an explicit tap, from pinned URLs, and are
  verified by SHA-256 before use.
- No accounts, telemetry, analytics, ads, crash reporting, Google Play services or Firebase.
- No background work and no background requests.

### What leaves the device

- **Web search**: the query goes to the chosen provider; an in-app result page then loads from that
  provider.
- **Image search**: the cropped, downscaled, re-encoded JPEG goes to the chosen reverse image
  search provider.
- **Online text recognition**: the screenshot or selection JPEG goes to Google Cloud Vision. This
  happens only when the On device / Online switch is on and a Google Cloud key is set.
- **Online translation**: the text goes to DeepL, Google Cloud Translation, Microsoft Translator,
  LibreTranslate or the AI endpoint. The fallback can also send it. Google Translate (web) puts
  the text in the page URL.
- **AI assistant**: the selected image or images and the question go to Duck.ai, Ask Brave or the
  custom endpoint. AI chat pages are third-party pages shown in the app's WebView.
- **Blocklists**: the configured list URLs are fetched only with **Update lists** or when a preset
  is added.

Network access is centralized in `net/Net.kt`. It accepts HTTPS, or plain HTTP only for
local-network hosts (self-hosted SearXNG, LibreTranslate, Ollama and similar). It sends no cookies
of its own, keeps no persistent connections beyond the JDK pool, and uses a generic browser
User-Agent. The in-app WebView disables file and content access, geolocation, camera and
microphone grants, pop-up windows, third-party cookies and mixed content. It opts out of WebView
metrics and Safe Browsing URL checks. First-party cookies are kept only when **Remember search site
choices** is on. Links to other sites open in the default browser. **Clear search site data**
deletes the WebView's cookies and site storage.

Android permissions are `INTERNET` and `ACCESS_NETWORK_STATE`, plus `POST_NOTIFICATIONS` for the
optional Android bubble. The accessibility service and the assistant role are special Android
accesses, not normal permissions. Quesel does not use `SYSTEM_ALERT_WINDOW`; its strips, overlay
bubble and pins are accessibility overlay windows. The Android bubble style uses a notification
bubble instead. Protected windows (banking apps, DRM video) capture as black.

## Backup and reset

| Setting | What it does |
|---|---|
| **Export settings** | Writes a JSON settings file. API keys are never exported. |
| **Import settings** | Reads a Quesel settings file. Unknown keys, wrong types and values outside a setting's choices or slider range are skipped. |
| **Reset to defaults** | Clears every setting after a confirmation. API keys and downloaded models are kept. |

The settings export contains the app's preference values, not the history, models or API keys.
Import shows a separate confirmation for settings that decide where data is sent (service URLs,
engines, network rules and similar); those values are applied only if you accept them. The history
is not part of either file. Android backup and device transfer exclude the app's data
(`allowBackup` is false and a no-backup rule is set).

## About Quesel

The **About Quesel** row shows the app version and the privacy summary: no accounts, analytics,
ads, crash reporting or Google Play services; screenshots stay in memory and are discarded when
the overlay closes. Quesel is licensed under AGPL-3.0-or-later; third-party components and models
keep their own licenses.
