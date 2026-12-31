// The result of a run as one little-endian byte array, read by QueselOcrResultCodec.
#pragma once

#include "quesel_ocr/quesel_ocr.h"

#include <array>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace {

// Little-endian binary result: magic, width, height, line count, missing count, nine stage
// doubles (ms), missing model strings, then each line (text, confidence, quad) and its words.
constexpr uint32_t kResultMagic = 0x3652434fu;  // "OCR6" in little-endian bytes

void putU32(std::vector<uint8_t>& out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v));
    out.push_back(static_cast<uint8_t>(v >> 8));
    out.push_back(static_cast<uint8_t>(v >> 16));
    out.push_back(static_cast<uint8_t>(v >> 24));
}

void putI32(std::vector<uint8_t>& out, int v) {
    putU32(out, static_cast<uint32_t>(v));
}

void putF32(std::vector<uint8_t>& out, float v) {
    uint32_t bits = 0;
    std::memcpy(&bits, &v, sizeof(bits));
    putU32(out, bits);
}

void putF64(std::vector<uint8_t>& out, double v) {
    uint64_t bits = 0;
    std::memcpy(&bits, &v, sizeof(bits));
    for (int i = 0; i < 8; ++i) out.push_back(static_cast<uint8_t>(bits >> (8 * i)));
}

void putString(std::vector<uint8_t>& out, const std::string& s) {
    putI32(out, static_cast<int>(s.size()));
    out.insert(out.end(), s.begin(), s.end());
}

void putQuad(std::vector<uint8_t>& out, const std::array<quesel_ocr::Point, 4>& points) {
    for (const quesel_ocr::Point& p : points) {
        putF32(out, p.x);
        putF32(out, p.y);
    }
}

std::vector<uint8_t> encodeResult(const quesel_ocr::ImageResult& r) {
    std::vector<uint8_t> out;
    out.reserve(256 + r.lines.size() * 96);
    putU32(out, kResultMagic);
    putI32(out, r.width);
    putI32(out, r.height);
    putI32(out, static_cast<int>(r.lines.size()));
    putI32(out, static_cast<int>(r.missing_models.size()));
    const quesel_ocr::StageTimes& s = r.stages;
    putF64(out, s.decode_ms);
    putF64(out, s.det_pre_ms);
    putF64(out, s.det_infer_ms);
    putF64(out, s.det_post_ms);
    putF64(out, s.crop_ms);
    putF64(out, s.cls_ms);
    putF64(out, s.load_ms);
    putF64(out, s.rec_ms);
    putF64(out, s.total_ms);
    for (const std::string& dir : r.missing_models) putString(out, dir);
    for (const quesel_ocr::TextLine& line : r.lines) {
        putString(out, line.text);
        putF32(out, line.confidence);
        putQuad(out, line.points);
        putI32(out, static_cast<int>(line.words.size()));
        for (const quesel_ocr::Word& word : line.words) {
            putString(out, word.text);
            putF32(out, word.confidence);
            putQuad(out, word.points);
        }
    }
    return out;
}

}  // namespace
