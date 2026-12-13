#!/bin/sh
# Downloads the model fixtures used by core unit tests (desktop only), pinned by revision.
set -eu
cd "$(dirname "$0")/../core/fixtures"
H=https://huggingface.co
mkdir -p ocr mt-de-en
curl -fsSL -o ocr/det.onnx "$H/PaddlePaddle/PP-OCRv5_mobile_det_onnx/resolve/e6f4fa85f00e168c862bc462aebca69eef9b3d3d/inference.onnx"
curl -fsSL -o ocr/rec_latin.onnx "$H/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx/resolve/89d3a50e2c27e2e7cceeab0e944c25c807d5db4f/inference.onnx"
curl -fsSL -o ocr/rec_cyrillic.onnx "$H/PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx/resolve/9a32171fc5718746875e1a261818884517975013/inference.onnx"
X="$H/Xenova/opus-mt-de-en/resolve/399dfd68706739fffd503f876093e455ae268a06"
for f in onnx/encoder_model_quantized.onnx onnx/decoder_model_merged_quantized.onnx source.spm target.spm vocab.json; do
  curl -fsSL -o "mt-de-en/$(basename "$f")" "$X/$f"
done
sha256sum -c <<'SUMS'
a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d  ocr/det.onnx
7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498  ocr/rec_latin.onnx
b3018ef2b09a0250b6e0c8e871c927098363e5fd4df890cc68e8358eb0aaf1bd  ocr/rec_cyrillic.onnx
4cedda8f8c89b72a42b3c6cd1e7a27f2de24457093e3bf80cb3e46829641fcd8  mt-de-en/encoder_model_quantized.onnx
4712800584b2d77c2f9e620bf29523e2b20b62f65ade5011ee01780e2b0ea5d3  mt-de-en/decoder_model_merged_quantized.onnx
bbd1f495eea99c8e21ae086d9146e0fa7b096c3dfdd9ba07ab8b631889df5c9b  mt-de-en/source.spm
678f2a1177d8389f67b66299762dcc4fc567e89b07e212ba91b0c56daecf47ce  mt-de-en/target.spm
d5acea957b265a78554999144459c5e391e0df525864edc8287bc090290baa44  mt-de-en/vocab.json
SUMS
