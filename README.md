<img src=".github/logo.svg" width="96" align="right" alt="">

# Quesel

Circle to Search alternative for Android (short for "query by selection"). Freezes the screen so you can select text or objects to read, translate, scan, or search. OCR and translation run on device, nothing goes over the network unless you trigger an online action.

Early status, possible bugs - open an issue if any are found. Requires Android 11+, 64-bit (supports arm64 and x86_64). Quesel OCR is usable but still experimental and being actively worked on - use classic for stock models (slower and less accurate). Live translate is also experimental.

## Features

Full feature list: [FEATURES.md](FEATURES.md), Changelog: [CHANGELOG.md](CHANGELOG.md)

- **Activation:** Configurable screen edge triggers (hold, double tap, swipe), floating bubble (overlay or Android bubble), Quick Settings tiles, default assistant gesture, per-app exclusions.
- **Selection:** Circle, tap words / objects (up to 4 areas at once), auto-outlined objects with optional background removal for image search, scrolling long screenshots (down, up, or both ways), and up to 5 floating pins over other apps.
- **OCR:** On device [Quesel OCR](https://github.com/shkibd/quesel-ocr) (PP-OCR + Tesseract) containing 26 script groups, automatic script detection, slanted/photo text, speed profiles (Fast/Balanced/Accurate), native app text reading, optional cloud providers.
- **Translation:** Whole screen overlay (incl. Live Translate) over apps using Firefox Translations models (57 languages to/from English), plus an optional multilingual Opus-MT model. Online support for DeepL, Google Cloud, Microsoft, LibreTranslate, or a custom endpoint.
- **Web & image search:** DuckDuckGo, Google, Bing, Startpage, Brave, Ecosia, Qwant, SearXNG, custom URLs. Reverse image search via Google Lens, Bing, Yandex, TinEye, or custom servers (sends downscaled JPEG without EXIF). Opens in a WebView session with host blocklists, a browser Custom Tab, or Quesel's experimental native layout.
- **AI, codes & audio:** Selection sending to Duck.ai, Ask Brave or a custom OpenAI compatible endpoint. Scans 11 QR/barcode formats and detects links, phone numbers, e-mails, addresses, dates, prices. Reverse audio search (device playback or mic) via Shazam audio fingerprints (unofficial) or clip upload to AHA Music.
- **Other:** Locally encrypted search history, PNG saving, clipboard privacy flag, bottom panel or floating bar, light/dark/AMOLED/custom themes, overlay screen filters and much more.

## Limitations

Google reserves the system Circle to Search gesture (although this may change soon as of Android 18), so Quesel uses an accessibility service or the assistant gesture instead. Protected windows (banking apps, DRM video) capture as black, pre-reading the screen uses extra battery (configurable), on device translation is still behind cloud services.

## Data & networking

There are no accounts, background jobs, or third-party SDKs (no Play Services or Firebase). All network traffic routes through Quesel's own networking layer, which enforces custom network rules and usage counters in Settings. Models and blocklists only download when requested, from verified pinned URLs.

Screenshots stay in memory and are dropped when the overlay closes. History (text only unless thumbnails are enabled) and models live in app private storage excluded from Android backups and settings exports, and API keys are encrypted via Android Keystore. Permissions are limited (`INTERNET` and `ACCESS_NETWORK_STATE`), `POST_NOTIFICATIONS` is requested only for Android bubbles, and `RECORD_AUDIO` plus foreground-service permissions only when starting song recognition.

## Performance

Release build, typical full screen of text, warm:

| Phone | Full screen | Selection |
|---|---|---|
| Dimensity 6300 | 0.4 s | 0.4 s |
| Snapdragon 845 | 0.4 s | 0.5 s |

## Building

Requires JDK 17+, Android SDK (`android-37.0`, build-tools 36), NDK r30 (`30.0.16248370`), CMake 4.5.1, and `ninja`. The first build compiles `ncnn` and `bergamot-translator` from source (~20 min).

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk

./tools/fetch_test_models.sh && ./tools/fetch_vision_fixtures.sh
./gradlew :core:test
```

- **Timing:** Use `./gradlew :app:assembleBench` (release-compiled with test hooks); debug builds are much slower.
- **Release signing:** Gradle properties `quesel.keystore`, `quesel.keystore.password`, `quesel.key.alias`, `quesel.key.password` (or `QUESEL_*` environment variables).

After installing, open Quesel and tap **Set up Quesel** to enable the accessibility service and download models; it shows **Ready** once both are done.

## Project layout

- `core/` – plain Kotlin OCR, translation, search, and settings logic (desktop-tested with real models)
- `app/` – Android app: triggers, overlay, settings, model store, network layer
- `third_party/quesel-ocr/` – OCR engine copied from its own repo
- `third_party/ncnn/` – `ncnn` build script and patches (fused activation, ~25% faster recognition, identical output)
- `tools/` – translation engine build, model catalogue generator, test reference scripts

## License

AGPL-3.0-or-later (`LICENSE`). The ncnn patches are BSD-3-Clause. Third-party code and downloaded models keep their own licenses; see `NOTICE.md`.

## Notes

AI was used to help create this project.
