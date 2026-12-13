<img src=".github/logo.svg" width="96" align="right" alt="">

# Quesel

**Query by selection.** A private, local-first alternative to Circle to Search for Android.

Freeze the screen, select anything on it, and read, translate, scan or search it. Recognition
and translation run on the device; nothing is sent anywhere unless you choose an online action.

Status: early (0.x), not on any store yet. Android 11+, 64-bit (arm64; x86_64 for emulators and
Chromebooks).

## Features

Full list of features and settings: [FEATURES.md](FEATURES.md)

### Activation
- Hold, double-tap or swipe in from a screen edge (configurable per edge)
- Or the system assistant gesture, with Quesel as the default assistant

### Text recognition (OCR)
OCR is experimental and still being improved: expect misreadings, especially on mixed scripts.

- On device: PP-OCRv5/v6 on ncnn
- Scripts: Latin (30+ languages), Cyrillic, Chinese, Japanese, Korean, Arabic, Greek, Thai,
  Devanagari
- Speed modes: Fast, Balanced, Accurate
- Text exposed by apps is used directly; the rest of the screen is read in advance
- Online (optional): Google Cloud Vision

### Translation
- Whole screen, drawn over the original text
- On device: Firefox Translations models, 57 languages to and from English
- Online (optional): DeepL, Google Cloud, Microsoft, LibreTranslate, AI endpoint

### Web search
- DuckDuckGo, Google, Bing, Startpage, Brave, Ecosia, Qwant, SearXNG
- Custom URL
- Results shown in the overlay

### Image search
- Google Lens, Bing, Yandex, TinEye
- Custom endpoint
- On tap by default, or right away (quick setup), with Google Lens by default; uploads the
  cropped, downscaled selection

### Codes
- QR codes and barcodes, detected anywhere on the screen

### Other
- Local search history (never backed up or exported)
- Save selection or screen as PNG
- Ask an OpenAI-compatible model about the selection
- Open links, phone numbers and e-mail addresses
- Bottom panel or floating bar; light, dark and black themes; accent colours; screen filters

## Privacy

- No accounts, telemetry, analytics, ads, Google Play services or Firebase
- Permissions: `INTERNET`, `ACCESS_NETWORK_STATE`; `POST_NOTIFICATIONS` only for the optional
  Android bubble style, asked for when you choose it
- All network access goes through `app/.../net/Net.kt`: global offline switch, per-feature
  rules (allowed / unmetered only / blocked), data use shown in Settings
- No background work
- Screenshots stay in memory and are discarded when the overlay closes; the local history (on by
  default) keeps text, plus a small picture of the selection only with thumbnails turned on
- Models download only on request, from pinned URLs, verified by SHA-256
- API keys encrypted with a non-exportable Android Keystore key
- Image search results open in a locked-down WebView with trackers blocked, or in your browser

## Limits

- No access to the system Circle to Search gesture (reserved for Google's app); Quesel uses an
  accessibility service or the assistant gesture instead
- Screenshots need Android 11+ (`AccessibilityService.takeScreenshot`)
- Protected windows (banking apps, DRM video) capture as black
- Reading the screen in advance costs some battery; it can be turned off
- On-device translation is below DeepL/Google quality

## Performance

Release build, full screen of text, warm:

| Phone | Full screen | Selection |
|---|---|---|
| Dimensity 6300 | 0.9 s | 0.5 s |
| Snapdragon 845 | 0.8 s | 0.4 s |

## Building

Requires JDK 17+, Android SDK (platform `android-37.0`, build-tools 36), NDK r30
(`30.0.16248370`), CMake 4.5.1 and ninja. The first build compiles ncnn and bergamot-translator
from source (~20 min).

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk

./tools/fetch_test_models.sh && ./tools/fetch_vision_fixtures.sh
./gradlew :core:test
```

- Timing: use `./gradlew :app:assembleBench` (release-compiled, with test hooks); debug builds
  are much slower
- Release signing: Gradle properties `quesel.keystore`, `quesel.keystore.password`,
  `quesel.key.alias`, `quesel.key.password` (or `QUESEL_*` environment variables)

After installing: open Quesel, tap **Turn on Quesel**, and download models under
**On-device models**.

## Project layout

- `core/` – OCR pipeline, script merging, tokenizer, JSON parser (plain Kotlin, tested on the
  desktop with the real models)
- `app/` – Android app: triggers, overlay, settings, model store, network layer
- `third_party/ncnn/` – ncnn build script and patches (fused activation, ~25% faster
  recognition, identical output)
- `tools/` – translation engine build, model catalogue generator, test reference scripts

## How this was made

AI was used to help create this project.

## License

AGPL-3.0-or-later (`LICENSE`). The ncnn patches are BSD-3-Clause. Third-party code and
downloaded models keep their own licenses; see `NOTICE.md`.
