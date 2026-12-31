# Third-party code, models and data

Quesel's own code is licensed under the GNU Affero General Public License v3.0 or later
(`LICENSE`). The patches in `third_party/ncnn/patches/` are BSD-3-Clause, like ncnn. Everything
below keeps its own license.

## Built into the app

| Component | License | Source |
|---|---|---|
| ncnn 20261020 (Tencent) | BSD-3-Clause | Official source release, built by `app/native.gradle.kts` with the patches in `third_party/ncnn/patches/` |
| Quesel OCR text recognition engine | Quesel's own, see `third_party/quesel-ocr/SOURCE.md` | `third_party/quesel-ocr` |
| — opencv-mobile 4.14.0 (OpenCV core and imgproc) | Apache-2.0 | github.com/nihui/opencv-mobile, release v38 |
| — Tesseract 5.5.1 | Apache-2.0 | github.com/tesseract-ocr/tesseract |
| — Leptonica 1.87.0 | BSD-2-Clause | github.com/DanBloomberg/leptonica |
| SongRec's audio fingerprint (marin-m and contributors), rewritten in Kotlin | GPL-3.0-or-later | github.com/marin-m/SongRec; `core/src/main/kotlin/org/quesel/core/audio/ShazamSignature.kt` |
| CLD3 (Compact Language Detector v3, Google) | Apache-2.0 | github.com/google/cld3 at `b48dc465`, converted with `tools/cld3/convert.py` |
| bergamot-translator (Mozilla / browsermt) | MPL-2.0 | github.com/browsermt/bergamot-translator at the commit pinned in `tools/bergamot/build-android.sh`, with the build fixes in `tools/bergamot/scripts/` |
| — Marian (in bergamot-translator) | MIT | |
| — ruy, SentencePiece (in bergamot-translator) | Apache-2.0 | |
| — PCRE2 (in bergamot-translator's sentence splitter) | BSD-3-Clause | |
| Service logos of Simple Icons 16.41.0 (`ic_brand_*.xml`) | CC0-1.0 | github.com/simple-icons/simple-icons. The names and logos belong to their owners; Quesel shows them only to tell the services apart |
| ZXing core | Apache-2.0 | Maven Central `com.google.zxing:core` |
| Material Components, AndroidX Preference | Apache-2.0 | Google Maven |
| ONNX Runtime Java bindings | MIT | Maven Central `com.microsoft.onnxruntime:onnxruntime-android` (the native library is downloaded on demand, see below) |

Under MPL-2.0, the source of bergamot-translator as built is the pinned upstream commit plus the
patches applied by `tools/bergamot/scripts/patch-bergamot.py`; the C API Quesel adds around it
is in `tools/bergamot/api/`.

## Downloaded only when you ask

These are fetched from the pinned URLs in `app/src/main/assets/models.json` and
`app/src/main/assets/quesel-ocr-models.tsv` (a release of github.com/shkibd/quesel-ocr) and checked
against their SHA-256 before use.

| What | License | From |
|---|---|---|
| PP-OCRv5 / PP-OCRv6 text detection and recognition models (PaddlePaddle) | Apache-2.0 | ncnn conversions by huggingface.co/qefro/pp-OCRv5-6-ncnn, checked against PaddlePaddle's official models |
| YOLOE-26s prompt-free object finder (Ultralytics) | AGPL-3.0 | Our ncnn conversion of the official checkpoint `yoloe-26s-seg-pf.pt` (github.com/ultralytics/ultralytics) for a fixed 640 × 288 input, made by `tools/vision_eval/outline/export_yoloe.py` |
| EdgeTAM object outlines at a tap (Meta Platforms, Inc.) | Apache-2.0 | Our ncnn conversion of the official checkpoint (github.com/facebookresearch/EdgeTAM) for a fixed 1024 × 448 input |
| Quesel OCR models: PP-OCRv5 / PP-OCRv6 detection, recognition and text line orientation (PaddlePaddle) | Apache-2.0 | Our ncnn conversions |
| Quesel OCR models: Tesseract readers (tessdata_fast, tessdata_best) | Apache-2.0 | github.com/tesseract-ocr |
| Quesel OCR models: Kurdish and Arabic-script readers (`ckb28_rec`, `arx113_rec_v2`) | Apache-2.0 | Trained by us from the PaddleOCR Arabic reader on Wikipedia text (CC BY-SA 4.0) drawn with OFL-1.1 fonts |
| Quesel OCR models: Cyrillic and Latin readers (`cyrd_rec_v2`, `latd_rec_v3`) | Apache-2.0 | Trained by us from the PaddleOCR Cyrillic and Latin readers on words from HPLT 2.0 (CC0 1.0), drawn with OFL-1.1 and Apache-2.0 fonts over Open Images photos (CC BY 2.0) |
| Quesel OCR models: reader for text seen from the side (`v6_small_rec_side_v3`) | Apache-2.0 | Trained by us from PP-OCRv6 small on rendered lettering with OFL-1.1 and Apache-2.0 fonts and Poly Haven surroundings (CC0 1.0), HPLT 2.0 words (CC0 1.0), Tatoeba sentences (CC BY 2.0 FR) and Open Images photos (CC BY 2.0) |
| Quesel OCR models: script and page language classifiers (`script_cls_*`, `lang_route_v3`) | Apache-2.0 | Trained by us on Tatoeba (CC BY 2.0 FR) and HPLT 2.0 (CC0 1.0) text drawn with OFL-1.1 and Apache-2.0 fonts over Open Images photos (CC BY 2.0), and Wikipedia word counts |
| Quesel OCR models: word tables (`lex_*`, `word_table_v1`) | CC0-1.0 | Word counts from HPLT 2.0 (CC0 1.0) |
| Firefox Translations models (Mozilla) | MPL-2.0 | Firefox's own model CDN |
| Opus-MT multilingual → English (Helsinki-NLP) | Apache-2.0 on its model card (`Helsinki-NLP/opus-mt-mul-en`); the OPUS-MT project states CC-BY 4.0 | ONNX export by Xenova on Hugging Face |
| ONNX Runtime native library (Microsoft) | MIT | The official Maven Central AAR; only needed for the Opus-MT model |

The `.param` files in `app/src/main/assets/ncnn-lat/` are rewrites of the PP-OCRv5 detector and
recognizer graphs (Apache-2.0) that use the fused activation from the ncnn patches. The
downloaded weights are unchanged.

## Test data

`core/fixtures/vision/pizza.jpg` and `bottle.jpg` are synthetic screenshots that contain crops of
two COCO val2017 images (000000357903 and 000000236914). COCO annotations are CC BY 4.0; the
images belong to their Flickr authors under the licenses listed at cocodataset.org.
`core/fixtures/ocr/images/pl_wiki.png` and `ru_wiki.png` are crops of Polish and Russian
Wikipedia infoboxes (text CC BY-SA 4.0, Wikipedia contributors). The other test screenshots are
generated by `tools/ocr_fixtures.py`.
