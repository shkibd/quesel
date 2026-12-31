# Quesel features and settings
Quesel freezes the screen to select, read, translate, scan or search anything on it.

## Contents
- [Quick setup](#quick-setup)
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
- [Sound](#sound)
- [Network and privacy](#network-and-privacy)
- [Backup and reset](#backup-and-reset)
- [About Quesel](#about-quesel)

## Quick setup
- The first row of the settings. It is called **Set up Quesel** while the accessibility service is off or no text recognition is installed, and **Quesel stopped** when Android has stopped the service. A dot marks choices that came with an update.
- **Ready** says how Quesel opens with the present settings; **Open accessibility settings** is always there.
- **Text recognition**: every script of Quesel OCR is selected on a new phone; **Choose scripts** opens the list to leave some out. **Translation**: the languages of the phone. **Selection**: the object model. One button downloads what is ticked and shows the size first (about 120 MB of text recognition with every script, 26 MB without any, and 46 MB for the object model); progress stays visible and a stopped download goes on where it was.
- **After selecting** chooses what a circled area does first, and with which service. **Overlay and results** holds **Read the screen in advance** and **Results in Quesel's own layout**.
- **Model updates** appears when an older version left models: it downloads newer ones or removes those nothing uses. After an update from 0.1.3 or earlier, the old text recognition (Classic) stays in use until Quesel OCR is downloaded here.
- **Settings search**: the search button finds settings, their choices, services, languages and models; long lists (languages, apps) have a search of their own.

## Activation
- No launcher screen, with the settings app as the launcher entry; captures start from a screen-edge trigger, floating bubble, Quick Settings tile or assistant gesture; the accessibility service is needed for triggers, bubble, tiles, long screenshots, live translation and pins, while the assistant gesture uses Android's screenshot.
### Screen-edge triggers
- A strip on any edge; each trigger has its own edge, gesture, size, position and start mode; **Add a trigger** asks for the edge and adds **Trigger 1**, **Trigger 2**, and so on.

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
| **Show the strip** | on, off | off (stays on after an update from 0.1.3 or earlier) |
| **Pass short taps through** | on, off | on |
| **Haptic feedback** | on, off | on |
| **Remove this trigger** | action | — |

- **Hold duration** and **Open the overlay** apply to Long press; **Show the strip** off leaves an invisible active strip; **Pass short taps through** sends taps underneath (after the double-tap wait); a left or right swipe trigger stays out of the system back gesture; **Haptic feedback** ticks when the trigger fires.
- **Excluded apps**: triggers and bubble inactive, captures refused, live translation stops and history records nothing; checked for focused and other visible windows, including split screen.
### Floating bubble
- Draggable round button that snaps to a side on release; a tap captures in the start mode, a long press opens the **Quesel 1**, **Quesel 2** and **Quesel 3** actions, and dropping it on the dismiss target turns it off; hidden while the overlay is open, in excluded apps and in landscape with **Hide in landscape** (bubble and triggers).

| Setting | Choices | Default |
|---|---|---|
| **Show the bubble** | on, off | off |
| **Bubble style** | Quesel overlay (no extra permission), Android bubble | Quesel overlay (no extra permission) |
| **Size** | 40–80 dp, steps of 4 dp | 56 dp |
| **Opacity** | 25–100%, steps of 5% | 90% |
| **Hide in landscape** | on, off | on |
| **System bubble settings** | action, shown for the Android bubble | — |

- The Android bubble needs notification permission on Android 13 and newer; if refused, the overlay bubble stays; **System bubble settings** shows the platform state and opens the system settings.
### Quick Settings tiles
- Three tiles, one action each; a tap collapses the shade and captures the screen in that mode; without the accessibility service a tile opens Activation settings.

| Setting | Choices | Default |
|---|---|---|
| **Quesel 1** | Select (circle to search), Select text, Translate screen | Select (circle to search) |
| **Quesel 2** | Select (circle to search), Select text, Translate screen | Select text |
| **Quesel 3** | Select (circle to search), Select text, Translate screen | Translate screen |
### Use as digital assistant
- **Use as digital assistant** opens the system voice input settings; with the accessibility service on, the assistant gesture captures through the service (excluded apps refused, pins and bubble left out); without it, Quesel uses Android's assistant screenshot, where excluded apps cannot be checked.

## Overlay and selection
- Frozen screenshot; circle, scribble or tap selects with corner handles; **Select more** appends an area, up to four. Each has a chip that turns it on or off: actions use the areas that are on, and their results stand below each other, one section per area. A tap inside an area that is off turns it on; back closes an open result page, then the selection or mode, then the overlay.
- Modes:
  - **Select (circle to search)**: circle, scribble or tap a region.
  - **Select text**: every word selectable, slanted text along its own slant, Hebrew and Arabic from right to left; the text bar has Copy, Search, Translate, Share, Select all and an action for a detected link, address, date, price or other item; the panel's checked **Text** icon leaves the mode.
  - **Translate screen**: translation drawn over the original text; tap to compare; a drag circles a region over the translation, and the **Circle to select** button in the bar turns that off or on.
  - **Select text** and **Translate screen** combine: the translation's words and the text left untranslated are selectable, and a tap on no word shows the original, whose words are then selectable.
- The floating bar has an arrow under it that hides the controls or opens the full panel (**Bottom arrow**); with a word selection the frozen screen slides up so the selection stays above the panel, and the panel rises just enough to keep the search field above the keyboard.
- **More** menu, growing out of its button: **Long screenshot**, **Live translate** (service running), **Save**, **Share**, **History**, **Settings**; starting **Live translate** from the floating bar turns the bar into the live translation bar.
- A capture started while the overlay is open (a tile, the assistant gesture) closes the overlay first and captures the app underneath. The overlay also closes when another app comes up over it, and closing it stops reading, translation and searches that nobody sees any more. The bubble and pins come back after unlocking.
- The panel has **Save** and **Share** as icons beside the search field and the other actions as large icons below it, side by side. They follow **Action order**, only applicable: **Search image**, **AI chat**, **Read text** (the transcription, with Copy, when the text is already read), **Translate**, **Search text**; the toolbar has **Pin**, **Select more**, for an object found by a tap **Object only** / **Whole area**, and a × that deselects that one area. With nothing selected the icons are **Search screen**, **Text**, **Audio** and **Translate**; icons that both sets have stay while the others fade in and out. A panel that was open before the selection stays open after the ×.
- Objects in the pictures on screen get a light along their own edges, and a tap inside one selects it; circling an area also outlines the smaller objects inside it. **Object only** makes an image search send just that object, on white; **Whole area** sends the rectangle around it. Switching while the results of an image search are open repeats the search. Landscape screens and long screenshots get no lights, but a tap there still finds the object.
- **Save** writes the selection or whole screen as PNG to Pictures/Quesel; **Share** sends a JPEG through the system share sheet from memory, dropped after two minutes; no storage permission.
### Overlay settings
| Setting | Choices | Default |
|---|---|---|
| **When activated** | Select (circle to search), Select text, Translate screen | Select (circle to search) |
| **Text / Translate switch** | on, off | off |
| **On device / Online switch** | on, off | off |
| **After selecting a region** | Read the text, Read and translate the text, Search the web for the text, Search the image, Ask AI about the image, Nothing (choose an action) | Read the text |
| **Screen button in the search bar** | Search the screen image, Transcribe the screen, Translate the screen, Ask an AI chat about the screen | Search the screen image |
| **Action order** | drag to reorder the five actions | Search image, AI chat, Read text, Translate, Search text |
| **Panel style** | Bottom panel, Floating bar | Floating bar |
| **Bottom arrow** | Hides the controls, Opens the panel | Hides the controls |
| **Show the panel when opened** | on, off | on |
| **Close button** | on, off | on |
| **Settings button in the overlay** | on, off | off |
| **Haptic feedback** | on, off | on |
| **Search results open at** | Half height (pull up for more), Full height | Half height (pull up for more) |

- **When activated** is the start mode for captures that do not name one; **Text / Translate switch** shows the mode switch; **On device / Online switch** chooses online or on-device recognition and translation per use. Where both do not fit beside the round buttons, they show icons, and only the picked source its name.
- **After selecting a region** runs automatically; **Nothing** shows only the actions; QR and barcode scanning still runs alongside text reading, while the whole-screen scan is separate.
- **Panel style** is a bottom panel or a floating bar that grows into the panel; **Show the panel when opened** off leaves the bottom clear; **Close button** off leaves the back gesture; **Settings button in the overlay** adds a gear that opens settings and closes the overlay; **Search results open at** sets in-app height (browser Custom Tab half height when chosen and supported).
- **Haptic feedback** covers opening, lasso start and finish, selection snapping and word crossing, following system touch feedback.
### On-device analysis settings
| Setting | Choices | Default |
|---|---|---|
| **Use the apps' own text** | on, off | on |
| **Read the screen in advance** | on, off | on |
| **Words ready to tap** | on, off | on |
| **Smart selection on tap** | on, off | on |
| **Smart selection on circles** | on, off | on |
| **Glow objects when the overlay opens** | on, off | on |
| **Search objects without their background** | on, off | off |
| **Find QR codes and barcodes** | on, off | on |
| **Use Android's text classifier** | on, off | on |

- **Use the apps' own text**: exact accessibility text at capture, on device; text in pictures is still read with OCR. **Read the screen in advance**: whole-screen OCR on open, using extra battery.
- **Words ready to tap**: once read, words can be selected on the frozen screen without opening **Text**: tap one, or hold it and drag for more. Nothing is highlighted; **Text** still highlights every word, at once because the reading is done. A drag still circles, and a tap beside the words still selects the object there. Needs **Read the screen in advance**.
- **Smart selection on tap**: object under the finger instead of a square, with fallback; the object model is a one-time download. **Smart selection on circles**: a circle drawn around one object selects exactly that object; around several things, a scene or text it stays as drawn. **Glow objects when the overlay opens** outlines the objects found in pictures, and needs the same model and works after the screen has been read; on a screen without pictures it does nothing. **Search objects without their background** is the starting choice for **Object only**. **Find QR codes and barcodes**: scans and outlines codes on open.
- **Use Android's text classifier**: selected text goes to the platform classifier (Android System Intelligence on phones with Google services, otherwise the maker's service) for extra date and address chips; off keeps text inside Quesel, with only its own patterns. Language identification never uses it.
### Codes and detected details
- Formats: QR Code, Data Matrix, Aztec, PDF417, EAN-13, EAN-8, UPC-A, UPC-E, Code 128, Code 39 and ITF.
- A found code is outlined; its card has the decoded text, payload actions (link, e-mail, phone number, Wi-Fi settings and so on) and **Copy**; text chips cover links, e-mail addresses, phone numbers, addresses, dates and prices, and a detected item in a text selection adds the action to the text bar.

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

- Dynamic colour needs Android 12 or newer (Android 11 keeps Quesel's purple); a custom background chooses text colour by luminance and disables **Light or dark** and **Pure black (AMOLED)**; **Pure black (AMOLED)** uses black instead of dark grey; **Match search pages to the theme (experimental)** repaints search and AI page backgrounds only, so some sites may look odd.
### Overlay appearance
| Setting | Choices | Default |
|---|---|---|
| **Option style** | Icons and chips, Compact text (Text \| Translate \| …) | Icons and chips |
| **Show services as** | Icon and name, Only the icon, Only the name | Icon and name |
| **Icons of the services** | first letter, logo, symbol or your picture for each service, and how that one is shown | the service's logo |
| **Animations** | on, off | on |
| **While text is being read** | Nothing, A scan down the screen, A soft light around the edge | A soft light around the edge |

- **Show services as** sets how search, chat, translation and song services stand in the panel; one service can differ from it on its own page. **Icons of the services** lists every search, chat, translation and song service with the icon that stands beside its name in the panel. Tap one to give it its first letter, another logo or symbol, or a picture from the phone; **Reset** brings its own icon back. The logos are part of the app, a picked picture is copied small into the app, and no site is asked for its icon.
- **Option style** chooses icons and chips or compact text; **Animations** covers opening, closing and panel animations, with the system animation speed still applying; **While text is being read** is the effect shown in Text mode while the screen is still being read.
### Object outlines and circling
| Setting | Choices | Default |
|---|---|---|
| Object outlines: **Colour** | Theme colours, White with a glow in the theme colours, Custom | Theme colours |
| Object outlines: **Time on screen** | as long as Quesel is open, 2, 3, 5, 10 or 30 seconds | as long as Quesel is open |
| Object outlines: **Glow** | 0–100%, steps of 5% | 80% |
| Object outlines: **Thickness** | 1–16 dp | 3 dp |
| Circling: **Colour** | Theme colours, White with a glow in the theme colours, Custom | White with a glow in the theme colours |
| Circling: **Trace** | stays until you lift the finger, fades quickly, fades, or fades slowly behind the finger | stays |
| Circling: **Glow** | 0–100%, steps of 5% | 100% |
| Circling: **Thickness** | 1–16 dp | 5 dp |

- The two looks are independent. A tap still selects an object after its outline has gone.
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

- The filter changes only the frozen screen; text recognition, codes, saving and searches use the original pixels; **Glow colours** shows for Colour glow, the three colour rows for Custom and the single rows for their own filter; **Filter strength** and **Grain** are hidden for None, and **Grain** adds film grain.

## Text recognition and on-device models
- **Quesel OCR** reads on the device: 26 scripts and groups of languages, mixed on one screen without choosing one, because it finds out which script each line is in. It reads slanted and curved text, text in photos and, as an extra, text seen at an angle; puts columns in reading order; and leaves out icons and patterns that only look like letters.
- **Classic**, the earlier engine with the stock PP-OCR models, can still be chosen; it is slower and less accurate.
- **Use the apps' own text** supplies available text and OCR reads the rest, including text in pictures; long screenshots are always read on device.
- The online path uses Google Cloud Vision when the **On device / Online switch** is on, visible and a Google Cloud API key with Vision is set; it uploads a JPEG of the whole screen or selection, longest side 1600 px and quality 90, and never a long screenshot.

- **On-device models** page: **Text recognition**, **Translation languages**, **Any language → English (Opus-MT)** and **General**.
### Text recognition page
| Setting | Choices | Default |
|---|---|---|
| **On-device text engine** | Quesel OCR, Classic | Quesel OCR (Classic after an update from 0.1.3 or earlier) |
| **Text recognition speed** | Fast, Balanced, Accurate | Balanced |
| **Scripts and extras** (Quesel OCR) | text in photos; text seen at an angle; Arabic, Persian, Urdu and Kurdish; Armenian; Bengali and Assamese; Cyrillic; Hindi, Marathi and Nepali; Amharic and Tigrinya; Georgian; Greek; Gujarati; Punjabi; Hebrew; Kannada; Khmer; Korean; Lao; Malayalam; Burmese; Odia; Sinhala; Tamil; Telugu; Thai; Tibetan | everything but text seen at an angle |
| **Scripts to recognize** (Classic) | Latin script: English, Polish, German, French, Spanish, Italian, Czech, Turkish, … (32 languages); Chinese, Japanese + English; Cyrillic: Russian, Ukrainian, Belarusian + English; Korean + English; Arabic, Persian, Urdu; Greek + English; Thai + English; Hindi, Marathi, Nepali (Devanagari) (multi-select) | Latin script |

- With Quesel OCR, **Fast** reads every line once, **Balanced** uses the larger detector on photos and reads uncertain lines again, and **Accurate** reads every line twice.
- Latin, Chinese and Japanese belong to the set itself. Every other script is a part of 1–13 MB. **Scripts and extras** shows the size of each; **Apply** downloads what was ticked and deletes what was unticked. When a page needs a script that is missing, the overlay offers it.
- With Classic, **Fast**: PP-OCRv6 tiny, about three times faster than Balanced with about twice the errors, no Japanese; **Balanced**: PP-OCRv5 mobile and the script recognizers (default); **Accurate**: PP-OCRv5 detection with the PP-OCRv6 small recognizer, most accurate, 1.2–1.4 times slower than Balanced, covers Japanese.
- **Scripts to recognize** enables the PP-OCRv5 packs; each script needs its pack; offered packs are Latin (32 languages), Chinese, Japanese + English, Cyrillic (Russian, Ukrainian, Belarusian) + English, Korean + English, Arabic, Persian, Urdu, Greek + English, Thai + English, and Hindi, Marathi, Nepali (Devanagari).
- Rows list each script pack, the PP-OCRv6 speed models (tiny detection, tiny Latin and Chinese, small Latin and Chinese) and the PP-OCRv5 mobile detection model, with installed state, size and download or remove; downloads start only on tap, can be cancelled and resume, and files are checked against pinned SHA-256 hashes in app-private storage.
### Translation models
- **Translation languages** lists the Firefox Translations (Bergamot) packs: 114 pairs covering 57 languages to and from English, other pairs through English, installed first; each row downloads or removes a pair and the page shows installed count and size; **Any language → English (Opus-MT)** adds a downloadable ONNX Runtime engine from Maven Central and a multilingual Opus-MT model, SHA-256 verified. It is used for languages without a model of their own.
- When a language on the screen has no model yet and there is enough text in it, the overlay and Live Translate offer it: the language's own model, or the one for many languages (one download, slower and less accurate; not for Korean, Slovak, Tagalog, Persian and Uyghur, which it does not know well enough).

| Setting | Choices | Default |
|---|---|---|
| **Translation acceleration** | CPU (default), XNNPACK (optimized CPU kernels), NNAPI (NPU/GPU where supported) | CPU (default) |

- Changing **Translation acceleration** unloads the loaded models.
### General model settings
| Setting | Choices | Default |
|---|---|---|
| **Threads** | Automatic, 1 (lowest power), 2, 4 | Automatic |
| **Free model memory after idle (s)** | 5–600 seconds, steps of 5 | 60 seconds |
| **Benchmark** | action | — |

- **Threads** sets the inference thread count and unloads models when changed; **Free model memory after idle (s)** is how long models stay loaded after the last use; **Benchmark** measures latency and memory and shows the result in its summary.
- The object outline models (YOLOE, AGPL-3.0, and EdgeTAM, Apache-2.0) are used by **Smart selection on tap** and the object glow; the **On-device models** overview shows installed packs, space used, models in memory and a summary per page; models are app-private and excluded from Android backups, and a pack is removed from its row.

## Web search
- Web search opens the chosen provider with the query, in a locked-down in-app WebView or as a Custom Tab in the default browser; the result page's provider row switches provider while keeping the query.
- A selection search sends the selected text; the search field can also search the selected image with words.
### Web search settings
| Setting | Choices | Default |
|---|---|---|
| **Web search** | a list of services: DuckDuckGo, Google, Bing, Startpage, Brave Search, Ecosia, Qwant and your own; each offered or not, in your order, one used by default | DuckDuckGo; Ecosia and Qwant not offered |

- Tap a service to use it by default or change its icon and how it is shown; drag the handle to move it; the service used by default is always offered. **Add a service** adds any number of your own: a **SearXNG server** (its address, and whether its results show in Quesel, which fetches only the JSON result list, 15 results, safe search on) or a **Website** (an address with `%s` for the words). Each has its own name, address and icon, and can be changed or deleted later.
### Result pages, blocklists and cookies
| Setting | Choices | Default |
|---|---|---|
| **Show result pages** | In the overlay, In the browser (Custom Tab; half height in Chrome-based browsers) | In the overlay |
| **Results in Quesel's own layout** | on, off | off |
| **Strict in-app site allowlist** | on, off | off |
| **Block ads and trackers** | on, off | on |
| **Blocklists** | opens the list page: four known lists and your own, each on or off | none on |
| **Extra hosts to block** | one host or rule per line | empty |
| **Remember search site choices** | on, off | on |
| **Allow page dialogs** | on, off | off |
| **Clear search site data** | action | — |

- **Strict in-app site allowlist** keeps only the explicit search/result hosts (www/lens/translate/consent.google, www.bing.com, Yandex, DuckDuckGo, Brave, Startpage, Ecosia, Qwant, TinEye, Duck.ai, AHA Music and Shazam) and the addresses of your own services (matched by scheme, host and port) in the in-app WebView; other result links open in the default browser.
- **Block ads and trackers** applies to in-app result pages only and adds a built-in ad, analytics and tracking host list to the user's lists.
- **Blocklists** offers StevenBlack unified hosts (ads, trackers, malware, hosts format, about 80,000 entries), HaGeZi Light (ads, trackers, telemetry, `||host^`), HaGeZi Multi Pro (extended ads, trackers, malware, scams, `||host^`) and OISD small (plain domains), and takes the addresses of your own lists; ticking a list downloads it, unticking stops using it and deletes its file, and your own lists can also be removed; every row says how many hosts it holds or why its download failed.
- Lists can be hosts files (`0.0.0.0 host`), one host per line and `||host^` rules; they download only when ticked or with **Update lists** on that page, under the Model downloads rule, and a download that is not allowed says which network setting stops it; **Extra hosts to block** takes the same formats, keeps the entries in the settings and blocks the host and subdomains.
- **Remember search site choices** keeps first-party cookies and site storage of in-app result pages, cleared when the overlay closes when off; **Clear search site data** deletes them immediately; privacy: the query goes to the chosen provider (SearXNG: your server), in-app pages load provider content and blocked hosts are not requested, and links to other sites open in the default browser.
- **Allow page dialogs** lets result pages show their own messages, questions and "Leave this page?" prompts; off dismisses them unseen.

## Image search
- Image search uploads the selection to a reverse image search provider and shows that provider's result page; it runs from **Search image**, the screen button set to image search, or **After selecting a region** set to Search the image.
- The upload is the cropped selection (or only the tapped object, see **Object only**), downscaled and re-encoded as JPEG without EXIF or other metadata; several areas are combined into one image; words in the search field are passed to Google Lens, Bing and Yandex, while TinEye and your own servers take no words.
### Image search settings
| Setting | Choices | Default |
|---|---|---|
| **Image search** | a list of services: Google Lens, Bing Visual Search, Yandex Images, TinEye and your own; each offered or not, in your order, one used by default | Google Lens |
| **If an upload fails, try the next one** | on, off | off |
| **Uploaded image size (longest side)** | 256–2048 px, steps of 64 px | 1024 px |
| **Uploaded JPEG quality** | 40–95%, steps of 1% | 80% |

- **Results in Quesel's own layout** shows the results of every search service as a list in the panel, like Circle to Search does: the AI Overview with its sources, picture matches in columns, web results and the service's tabs. Quesel reads them from the service's own page, which loads out of sight because the sites only answer a browser; a button next to **Open in browser** switches between the two. A picture opens its site directly. **AI Mode** shows the conversation, says when it is thinking or writing, and there the search field asks a follow-up question; when Google wants its cookie question answered first, its page is shown for that. When the page cannot be read, the page itself is shown.
- The fallback tries only the next provider and only when no provider was picked; **Add a service** adds an **Image search server** of your own, which must answer the multipart POST with a redirect, with the name of the form field for the picture; a Google consent page is shown and the upload retried with the same provider after it is answered.
- Privacy: the selection leaves the device only for this action, to the chosen provider; the result page loads in the WebView or browser per **Show result pages**; image searches appear in History.

## History
- Local history of searches, translations, image searches, AI chats and opened codes; the **Search history** row opens it; it is grouped by day and stored app-private, excluded from Android backups and the settings export.
- Toolbar search; tap to reopen a result page (overlay or browser, per settings) or copy a translation; long-press or swipe deletes, and a swipe can be undone; the toolbar has clear history and a settings shortcut.
- A result address too long to keep is built again from the query when reopened (web searches with a built-in provider, Google Translate's page); an entry whose text was cut, or whose page cannot be built again (SearXNG, a custom search, uploads), shows **Shortened** and is only copied.
### History settings
| Setting | Choices | Default |
|---|---|---|
| **Keep history** | on, off | on |
| **Save thumbnails of selections** | on, off | off |
| **Delete history older than** | Never, 1 day, 7 days, 30 days, 90 days | 30 days |
| **Clear history** | action | — |

- **Keep history** records on this device only and asks whether to delete existing entries when turned off; **Save thumbnails of selections** keeps a small JPEG of the selection per entry, never of the whole screen (screen translation and screen searches keep only text), otherwise only text; screens from excluded apps are not recorded, and with an exclusion list, screens from unknown apps are not recorded either.
- **Delete history older than** removes older entries automatically, with Never disabling age-based deletion and an entry limit of 1000; **Clear history** deletes entries and thumbnails and clears the in-memory result and translation caches; results of an overlay opened before the clear are not recorded.

## Translation
- Translates a selection, a text selection, the whole screen, or live over other apps; on-device translation uses Firefox Translations (57 languages to and from English, other pairs through English) and the optional Opus-MT model for any language to English.
- Online translators are chosen per use in the **Translate with** row or set as the default; **Translate screen** draws translated blocks over the original text in place, and a tap compares.
- **Whole screen**: the page decides its language, and text already in the target language, such as menus, stays as it is; a short label follows the page unless it is in another script. Paragraphs, lists, menus and table columns are told apart, and a sentence is translated as a whole when it is wrapped or has links, footnotes or other colours in it. Blocks fill in as they are ready, in the colours, size and spacing of the original.
- The language picker has **From** and **To**; the target is remembered and the source applies to the current overlay only; automatic source detection works per text, so mixed-language screens are handled; it runs in the app with Google's CLD3 model (Apache-2.0), with Traditional and Simplified Chinese told apart by their characters.
- After a selection is translated, the panel's header is a **From → To** selector that translates again on change; the top-right language chip steps aside while it is shown.
### Translation settings
| Setting | Choices | Default |
|---|---|---|
| **Translate into** | English, Polish, German, French, Spanish, Italian, Dutch, Russian, Ukrainian, Czech, Chinese, Arabic, Finnish, Swedish, Danish, Hungarian, Indonesian, Vietnamese, Hindi, Romanian, Japanese, Korean, Turkish | the device language, or English when unknown |
| **Translator** | On device, DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate, AI assistant | On device |
| **Translator fallback** | None, On device, DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate, AI assistant | None |
| Live translate: **Offer a missing language for** | 2–30 seconds | 8 seconds |

- **Translate into** is the settings list; the overlay picker offers installed or catalogued Firefox packs for the local engine and the platform language list for cloud engines; **On device** uses Firefox models plus Opus-MT for uncovered languages.
- **Offer a missing language for** is how long the download stays in the live translation bar after the language has left the screen.
- **Translator** is tried first and **Translator fallback** when it fails, with None disabling fallback; picking one under **Translate with** uses that engine for the current text without the configured fallback.
### Online translators
| Setting | Choices | Default |
|---|---|---|
| **LibreTranslate URL** | self-hosted or public instance, for example `https://libretranslate.example.org` | empty |
| **LibreTranslate API key** | optional key for the instance | empty |
| **DeepL API key** | free plan: 500,000 characters a month | empty |
| **Google Cloud API key** | Cloud Translation (500,000 characters a month free) and, for online text recognition, Cloud Vision (1,000 images a month free) | empty |
| **Microsoft Translator key** | free tier: 2 million characters a month (Azure AI Translator) | empty |
| **Microsoft Translator region** | the resource's region, for example `westeurope`; empty for global resources | empty |

- API keys are encrypted with a non-exportable Android Keystore key, never written to the settings export, and sent only to the server they were saved for: a LibreTranslate key does not follow to another address. The key rows show whether a key is stored.
- Privacy: online translation sends the text to DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate or the AI endpoint, and the fallback can also send it; **Google Translate (web)** puts the text in the page URL, while **Google Lens** opens an image search of the screen; on-device translation keeps text, models and results on the device.

## AI assistant
- Ask an OpenAI-compatible model about a selection or the whole screen, or hand the selection to a web AI chat; custom endpoints use a base URL, a model and an optional key; the answer is a Markdown card and the chat is recorded in the history.
- Duck.ai and Ask Brave have no API: the selection goes into the page's upload field, the question into its box and the page's send button is pressed; if sending would accept the site's terms, Quesel fills the box and leaves the press to the user.
### AI settings
| Setting | Choices | Default |
|---|---|---|
| **Endpoints** | opens the endpoint list; add, edit or delete services | none |
| **AI chat order** | drag to reorder Duck.ai, Ask Brave and the custom endpoints | Duck.ai, Ask Brave |
| **Default question** | sent with the selection when the search bar is empty | What is this? |

- **Add endpoint** asks for a name, a base URL (for example `https://host/v1`), a model and an optional API key; the app calls `<base URL>/chat/completions` with images as base64 JPEG data URLs; the URL must be HTTPS, or plain HTTP only on a local network and without an API key; a stored key is deleted when the base URL moves to another server (also on settings import) unless a new key is entered.
- Editing replaces or removes the stored key and deleting an endpoint deletes its key; an endpoint without a model cannot be used; **AI chat order** puts the first provider on **AI chat** and the others in the panel; **Default question** is used when the search field is empty; AI as the translation engine uses the first custom endpoint in the chat order.
- Privacy: AI chats send the selected image or images and the question to Duck.ai, Ask Brave or the custom endpoint, with web pages in the in-app WebView and terms or consent left to the user; no AI request is made unless an AI action is chosen or AI is the translator; the **AI assistant and chats** network policy applies.

## Capture modes and pins
- **Long screenshot**: **More → Long screenshot** scrolls and stitches the screen into one tall image that reads top to bottom; with **Scroll direction** on **Ask each time**, a small menu near the bottom offers **Scroll down**, **Scroll up**, **Both ways** (the whole page, from the top) or **Cancel**, and the app underneath can still be scrolled to the starting point (on a short landscape screen the menu drops its hint line); the menu closes by itself after two minutes.
- While it runs, a pill shows progress and the number of frames, with **Stop** (opens what was captured, or says that nothing was yet) and a cancel button; it is hidden for every screenshot, and swipes start above it.
- It stops at the end (the app reports it cannot scroll further, or two identical frames), after 12 frames, on **Stop**, when the app changes, when a secure or excluded window appears, or when the accessibility service stops; swipes stay inside the captured app's window (split screen) and are not made once the app has changed; upward it only swipes while the app reports that it can scroll up, so it does not pull to refresh at the top of apps that report their scroll position, and a frame that does not continue the page ends it; **Both ways** first takes one screenshot (so apps that block screenshots or are excluded are never scrolled), reaches the top with accessibility scroll actions and captures downward from there, or from the current position when the app reports no scroll position (said when it ends); the image opens in the normal overlay and nothing is written to disk; the service is required.
- **Live translation**: **More → Live translate** translates the screen continuously over another app in a transparent, non-touchable accessibility overlay, using on-device OCR and translation only, with a floating language picker and close button; stops after ten minutes, on screen off, in an excluded app, on service restart or on close; translations stay still while the page does, move along with scrolled and zoomed content, and only what is new on the screen is read: the app's own text first, OCR for the rest; a language without a model is offered in the bar, with its progress while it downloads; Android 14+ captures the active app window up to three times a second while something moves and rarely on a still screen, older versions take a whole-display shot once a change has settled; frames and translations stay in memory; the service and models are required.
- **Pins**: **Pin** in the selection toolbar keeps a small copy of the selection above other apps; up to five pins, dragged, pinched or resized by the bottom-right grip, long-pressed to dim and closed by their close button; memory only, cleared when the accessibility service stops or is turned off; hidden during captures and the assistant screenshot; the service is required.
- Bubble, tile and assistant captures share the same screenshot and exclusion checks; the assistant path uses Android's screenshot or falls back to the service.

### Long screenshot settings
In **Overlay**:
- **Scroll direction**: **Ask each time** (default), **Down, from here to the end**, **Up, from here to the top** or **Both ways, the whole page from the top**; a fixed direction starts without the menu.
- **Scrolling pace**: **Normal** waits 0.9 s after each scroll; **Slow, for pages that load as they scroll** waits 2 s.

## Sound
**Audio**, the sound wave in the search bar or in the panel, names the song that is playing. Pick **This phone** or **Microphone**, then tap **Start**; nothing is recorded before that.
- From the search bar, the overlay closes and a small bar stays over the app, which works as usual: most players stop while the overlay covers them. **This phone** records what the phone plays (Android asks each time; some apps do not allow it), **Microphone** records the room. The bar can be dragged up and down.
- In the panel, **Audio** has the same buttons, and the microphone is recorded and answered there. Only **Start** with **This phone** closes the panel and goes on in the bar.
- With **This phone**, listening starts with the first sound, so there is a minute to press play. The song is looked up by itself after 5 seconds, and again after 11 when the first try finds nothing. **Stop** looks up what was heard so far. The song shows in the bar; **More** opens its Shazam page in the browser, or in the panel with **Open song pages in Quesel** (off by default) in **Sound**.
- The bar closes with its ×, when the screen locks, when an excluded app comes up, when another capture starts, or after ten minutes without use. Without the accessibility service, sound is recorded from the overlay.
- The phone makes a fingerprint of the recording and sends only that to Shazam, without a location. The lookup is not an official Shazam service and can stop working.
- The result offers Shazam's page, a YouTube search, a web search and a copy, and is kept in the history.
- **Send clip to AHA** gives the recording itself to the AHA Music website, shown in the panel. Nothing goes there without this tap.
- **Listen to** in **Sound** is the source that is picked at first: **Playback (what is playing)** (default) or **Microphone**. **Sound search** in **Network and privacy** limits it to Wi-Fi or turns it off, which also hides the sound wave in the search bar.
- **Test capture** records 5 seconds through the chosen source; the audio stays in memory.

## Network and privacy
### Network settings
| Setting | Choices | Default |
|---|---|---|
| **Offline mode** | on, off | off |
| **Web search** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Image search uploads** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Online text recognition** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Sound search** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Online translation** | Allowed, Unmetered networks only, Blocked | Allowed |
| **AI assistant and chats** | Allowed, Unmetered networks only, Blocked | Allowed |
| **Model downloads** | Allowed, Unmetered networks only, Blocked | Unmetered networks only |
| **Hide copied text** | on, off | off |
| **Keep results in memory** | 0–240 minutes, steps of 5 | 30 minutes |
| **Data used** | tap to reset the counters | — |

- **Offline mode** blocks every request, including model and blocklist downloads; the per-feature rows apply before any connection; **Model downloads** also covers blocklists and the optional ONNX Runtime.
- **Hide copied text** marks what Quesel copies as private: Android 13 and newer shows dots in the copy preview, and keyboards that respect the marker keep it out of their clipboard history.
- The small up and down arrows at the top of the panel stand for the data used since the overlay opened, result pages included. They take the accent colour once something went over the network; a tap shows how much was sent and received, and where the last answer came from.
- **Keep results in memory** reuses identical answers for web, image and AI results and for translations; they are removed when their time is up, and 0 keeps none; **Data used** shows sent and received bytes including model downloads and resets on tap.
### What stays on the device
- Screenshots stay in memory and are discarded when the overlay closes, except history thumbnails, an explicit **Save**, **Share** (JPEG from memory, dropped after two minutes) and pins (until the service stops); text recognition and on-device translation run on the device, and the apps' own text is read at capture time only.
- The history is local and excluded from Android backups and the settings export; API keys are encrypted with a non-exportable Android Keystore key; models and the ONNX Runtime download only after an explicit tap, from pinned URLs, verified by SHA-256.
- No accounts, telemetry, analytics, ads, crash reporting, Google Play services or Firebase; no background work or requests.
### What leaves the device
- **Web search**: the query goes to the chosen provider; an in-app result page then loads from that provider.
- **Image search**: the cropped, downscaled, re-encoded JPEG goes to the chosen reverse image search provider.
- **Online text recognition**: the screenshot or selection JPEG goes to Google Cloud Vision, only when the On device / Online switch is on and a Google Cloud key is set.
- **Sound search**: a fingerprint of the recording goes to Shazam; the recording itself goes to AHA Music only with **Send clip to AHA**.
- **Online translation**: the text goes to DeepL, Google Cloud Translation, Microsoft Translator, LibreTranslate or the AI endpoint; the fallback can also send it; Google Translate (web) puts the text in the page URL.
- **AI assistant**: the selected image or images and the question go to Duck.ai, Ask Brave or the custom endpoint; AI chat pages are third-party pages in the app's WebView.
- **Blocklists**: the configured list URLs are fetched only when a list is ticked or added, or with **Update lists**.

- Network access uses HTTPS, or plain HTTP only for local-network hosts; it sends no cookies of its own and uses a generic browser User-Agent.
- The in-app WebView disables file and content access, geolocation, camera and microphone grants, pop-up windows, third-party cookies and mixed content; it opts out of WebView metrics and Safe Browsing URL checks; first-party cookies are kept only when **Remember search site choices** is on; page dialogs (alert, confirm, prompt, "Leave this page?") are dismissed unseen unless **Allow page dialogs** is on.
- Links to other sites open in the default browser; **Clear search site data** deletes cookies and site storage; permissions are `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` for the optional Android bubble, and `RECORD_AUDIO` with `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROJECTION` and `FOREGROUND_SERVICE_MICROPHONE` for audio capture (asked only when a sound feature starts; playback capture also shows the system's capture prompt each session), the accessibility service and assistant role are special accesses, not normal permissions, and there is no `SYSTEM_ALERT_WINDOW` (the strips, overlay bubble and pins are accessibility overlay windows; the Android bubble uses a notification bubble).
- Protected windows (banking apps, DRM video) capture as black.

## Backup and reset
| Setting | Choices | Default |
|---|---|---|
| **Export settings** | action | — |
| **Import settings** | action | — |
| **Reset to defaults** | action | — |

- **Export settings** writes a JSON settings file with preference values only, not history, models or API keys; keys are never exported.
- **Import settings** reads a Quesel settings file and skips unknown keys, wrong types and values outside a setting's choices or slider range; it asks separately to confirm settings that decide where data is sent (service URLs, engines, network rules) and applies them only if accepted.
- **Reset to defaults** clears every setting after confirmation, removes the AI endpoints with their keys, and keeps the translation providers' keys and downloaded models; neither file contains the history; Android backup and device transfer exclude the app's data.

## About Quesel
- **About Quesel** shows the app version and the privacy summary: no accounts, analytics, ads, crash reporting or Google Play services; screenshots stay in memory and are discarded when the overlay closes.
- Quesel is licensed under AGPL-3.0-or-later; third-party components and models keep their own licenses.
