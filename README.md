<img src=".github/logo.svg" width="96" align="right" alt="">

# Quesel

**Circle anything on your screen. Read it, translate it, search it — on your phone, without
handing your screen to anyone.**

Quesel is a private, local-first alternative to "Circle to Search" for Android 11 and newer.
Hold the bottom edge of the screen until it ticks, and whatever you were looking at freezes
under your finger. Circle a word, scribble over a paragraph, tap a product in a photo. Quesel
reads it, translates it, finds the QR code in it, or looks it up, and then gets out of the way.

The part that matters: **by default nothing leaves your phone.** Text recognition and
translation run on the device. Search and image lookups happen only when you tap them, and
only with the provider you picked. No account, no analytics, no Google Play services. The
screenshot lives in memory and is gone when the overlay closes.

> Quesel is young and not on any store yet. It works well on the phones it was tested on, and
> it has rough edges. If you build it and something breaks, an issue is very welcome.

## What it does

- **Reads text** on the device: 30+ Latin-script languages plus Cyrillic, Chinese, Japanese,
  Korean, Arabic, Greek, Thai and Devanagari (PP-OCR models on ncnn). Select words, copy them,
  share them. Text the apps themselves expose is taken exactly and instantly, and the rest of the
  screen is read in advance while you are still deciding what to circle.
- **Translates** the whole screen, drawn over the original text. On-device with Mozilla's Firefox
  Translations models (57 languages to and from English), or with DeepL, Google Cloud, Microsoft,
  LibreTranslate or an AI endpoint, if you set one up.
- **Scans QR codes and barcodes**, found anywhere on the screen without aiming.
- **Searches the web** for the text you circled, using DuckDuckGo, Google, Bing, Startpage,
  Brave, Ecosia, Qwant, SearXNG or your own URL, with the results right inside the overlay.
- **Searches by image** with Google Lens, Bing, Yandex or TinEye. Only when you tap it, and only
  the cropped, downscaled selection.
- **Keeps a private history** of what you searched and translated, grouped by day and
  searchable. It is never backed up or exported.
- **Saves** a selection or the whole screen as a PNG, opens links, phone numbers and e-mail
  addresses it finds, and can ask an OpenAI-compatible model of your choice about what you
  circled.
- **Looks the way you like:** a bottom panel or a small floating bar, light, dark or black theme,
  wallpaper or custom accent colours, and a filter over the frozen screen.

## How fast is it?

Measured with release builds on real phones, reading every line of a full screen of text:

| Phone | Full screen | Circled selection |
|---|---|---|
| Dimensity 6300 (2024 budget phone) | 0.9 s | 0.5 s |
| Snapdragon 845 (2018 flagship) | 0.8 s | 0.4 s |

Because the screen is read while you are still circling, most selections show their text the
moment you lift your finger.

## Privacy, in practice

- **Only two permissions:** `INTERNET` and `ACCESS_NETWORK_STATE`, the second for the "unmetered
  only" rules. The build refuses Google Play services, Firebase and known telemetry SDKs, and
  strips the telemetry hook ONNX Runtime ships with.
- **One way to the network.** Every request goes through one file (`app/.../net/Net.kt`), with
  a global offline switch and per-feature rules: allowed, unmetered only, or blocked. Each
  feature's data use is shown in Settings. There is no background work of any kind.
- **Models download only when you ask,** from pinned URLs, each file checked against its SHA-256
  (`app/src/main/assets/models.json`).
- **API keys** for online services are encrypted with a non-exportable Android Keystore key.
- **Image search** shows the provider's own result page in a locked-down WebView: no JavaScript
  bridge, no file access, no third-party cookies. Known trackers and the providers' logging
  endpoints are blocked by default. Search engines don't offer result APIs, so this is the most
  private way to show their pages. You can also open results in your own browser instead.

## Honest limits

- **No system gesture.** Android gives the real "Circle to Search" gesture to Google's app only.
  Quesel uses an accessibility service with a touch strip on the screen edge, or the system
  assistant gesture if you make Quesel your default assistant. The accessibility service is also
  what takes the screenshot, and that API needs Android 11 or newer.
- **Protected screens stay black.** Banking apps, password managers and DRM video block
  screenshots, and Quesel respects that.
- **Reading in advance costs a little battery** each time you open the overlay. You can turn it
  off in the overlay settings.
- **On-device translation is good, not DeepL.** Every translation in the overlay has a one-tap
  switch to the online services you set up.
- **64-bit only:** arm64 phones, plus x86_64 for emulators and Chromebooks.

## Building it

You need JDK 17 or newer, the Android SDK (platform `android-37.0`, build-tools 36), NDK r30
(`30.0.16248370`), CMake 4.5.1 and ninja. The first build compiles the two native engines from
source: ncnn for text recognition, with the patches in `third_party/ncnn/patches/`, and
bergamot-translator for offline translation. That takes a while, around 15–25 minutes; later
builds reuse them.

```sh
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk

# Desktop tests run the real models; fetch them once:
./tools/fetch_test_models.sh && ./tools/fetch_vision_fixtures.sh
./gradlew :core:test
```

Open Quesel from the launcher, tap **Turn on Quesel** to enable the accessibility service, and
download the on-device models you want under **On-device models**.

To time anything, build `./gradlew :app:assembleBench`: it is compiled like a release build but
keeps the debug test hooks. Debug builds run the Kotlin parts many times slower and make every
measurement look worse than it is.

Release builds are signed when a key is configured with the Gradle properties `quesel.keystore`,
`quesel.keystore.password`, `quesel.key.alias` and `quesel.key.password`, or the matching
`QUESEL_*` environment variables. Keep them outside the repository.

## Where things are

- `core/` is plain Kotlin and runs on the desktop: the OCR pipeline, the rules for merging
  several scripts, the SentencePiece tokenizer and a small JSON parser. It is tested against the
  real models.
- `app/` is the Android app: triggers, the overlay, settings, the model store and the network
  layer.
- `third_party/ncnn/` has the build script and patches for ncnn. The patches add a fused
  activation that makes text recognition roughly a quarter faster, with bit-identical output.
- `tools/` has the translation engine build (`bergamot/`), the model catalogue generator and the
  reference scripts that produced the test expectations.

## How this was made

AI was used to help create this project.

## License

Quesel is free software under the **GNU Affero General Public License v3.0 or later**
(`LICENSE`). The ncnn patches are BSD-3-Clause, like ncnn itself, so they can go upstream.
Third-party code and the models Quesel downloads keep their own licenses; see `NOTICE.md`.
