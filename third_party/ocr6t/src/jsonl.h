#ifndef OCR6T_JSONL_H
#define OCR6T_JSONL_H

#include <string>
#include <vector>

#include "ocr6t/ocr6t.h"

namespace ocr6t {

// One JSONL record, keys matching tools/ref/ppocr_ref.py plus "stages".
std::string record_json(const std::string& image, int width, int height,
                        const std::vector<double>& latency_ms, const StageTimes& stages,
                        const std::vector<TextLine>& lines, bool include_chars = false,
                        int cascade_lines = -1, int tta_lines = -1,
                        bool include_reader = false, bool include_signals = false,
                        const std::vector<std::string>& missing_models = {});

}  // namespace ocr6t

#endif  // OCR6T_JSONL_H
