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
SUMS
