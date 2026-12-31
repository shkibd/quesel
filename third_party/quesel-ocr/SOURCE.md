# Quesel OCR engine (vendored)

The on-device OCR engine. It is developed in its own repository, https://github.com/shkibd/quesel-ocr
(Apache-2.0); this directory is an unmodified copy of its `engine/` sources (library, public header,
profiles, unit tests, README) at commit `7790dc11f4c6439e5813ea3432a0531ffbe32bd6` (31 Dec 2026).

- Do not change these files in Quesel. Engine changes are made upstream and arrive as a new drop:
  replace this directory with the new commit's `engine/{src,include,CMakeLists.txt,profiles,tests,README.md}`
  and update the commit above. The model list is written by `tools/gen_quesel_ocr_models.py TAG`
  for the release that belongs to the commit (here `models-2026.12.31`).
- The integration (build of the dependencies, the JNI shim and the Kotlin binding) lives outside
  this directory.
- Integration spec: `docs/quesel-ocr/INTEGRATION.md`; options and design notes: `README.md` here.
- Before 2026-12-23 the engine was called ocr6t here.
