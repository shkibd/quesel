# ncnn for Quesel

Quesel builds ncnn 20261020 from Tencent's official full-source release (BSD-3-Clause) instead
of using a prebuilt Android zip, so text recognition can use the fused-activation epilogue added
by the patches below.

## Patches

- `0001-ncnn-add-QueselLatV1-marker-fused-LAT-epilogue-7-8-a.patch`: adds the built-in no-op
  `QueselLatV1` marker layer and activation types 7 and 8 (fused affine/HardSwish epilogues) to
  Convolution, ConvolutionDepthWise and Requantize, with ARM and x86 kernels and fail-loud
  guards on unsupported backends. The rewritten `.param` files bundled in
  `app/src/main/assets/ncnn-lat/` use these types; stock ncnn refuses them at the marker layer,
  on purpose.
- `0002-arm82-avoid-latching-a53-a55-kernel-on-big.LITTLE-de.patch`: in `option.cpp`, does not
  latch an A53/A55 kernel on a big.LITTLE SoC in the default powersave mode.
- `0003-tests-add-and-extend-coverage-for-LAT-activation_typ.patch`: tests for activation types
  7/8 and the marker layer. Tests are off in the Android build, so this does not change the
  library.

The patches come from Quesel's OCR research, which rewrote the detector and Latin/Cyrillic
reader `.param` files and measured identical output on the test phones and x86_64, with
23–28% faster text recognition.

## Rebuild

`./gradlew :app:assembleDebug` does it; to run the build alone:

```
third_party/ncnn/build.sh \
  --zip ncnn-20261020-full-source.zip \
  --patches third_party/ncnn/patches \
  --ndk ~/Android/Sdk/ndk/android-ndk-r30 \
  --out app/build/ncnn/jniLibs \
  --abis arm64-v8a,x86_64
```

The build compiles with `-ffunction-sections -fdata-sections` and links with `--gc-sections
--icf=safe`, leaves out int8 (including its Quantize/Dequantize/Requantize layers), the whole
pixel API (`-DNCNN_PIXEL=OFF`, the JNI shim fills matrices itself) and every layer the OCR and
object-selection networks do not use (the list is in `build.sh`): 3.7 MB instead of 5.6 MB for
arm64, with identical OCR output on the test phones. A network with a new layer type needs that
layer added to the list.

The script unpacks the zip into a fresh directory, applies the patches in order and builds one
stripped `libncnn.so` per ABI with `SOURCE_DATE_EPOCH` and path prefix maps, so a build in
another directory produces the same bytes. It then builds Quesel's JNI shim
(`libquesel_ncnn.so`, `jni/` + `build-jni.sh`), a separate library that resolves ncnn's C API
at run time, so `libncnn.so` stays exactly the verified upstream build. For the desktop core
tests, `tools/ncnn_jni_host.sh` builds the same shim against the host JDK next to the fixture
`libncnn.so` (the tests skip when it is missing).
`--allow-toolchain-mismatch` turns the pinned
NDK/CMake version checks into warnings; it never relaxes the input hashes.

## Pinned hashes

Source zip `ncnn-20261020-full-source.zip` (24,676,014 bytes):
`699d9acc67489eee0993a551ca1ebc247bbf0f4e33babe1dec810e6a9a52b988`.

Patches:

- `0001`: `42beb3368d5dc4b84c352e842423ba3a52d7efa388eebed5b67ffb67a7675c9e`
- `0002`: `cc5922de4bbe8ac5481ab57f24070134465adaedb8484bc05120821e8c5e9ada`
- `0003`: `507a546531d110fc6a2e6b26ce1447ce3b228ac5ed1bf4ca48035d2171faa195`

Toolchain: NDK `30.0.16248370`, CMake `4.5.1`. With it the libraries rebuild as:

- arm64-v8a: `8c70d1d53acb78f7b2e102d87cea46e671afefc36845114f001c719d642e06f8`
- x86_64: `658c46c8bfd13483906b7eee01b67ef8af502519676dbcedc0f8f623636301a9`
