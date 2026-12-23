// JNI entry points for Quesel OCR (third_party/quesel-ocr) on Android and the desktop core tests.
// Handles are opaque ids into a registry; calls hold a shared_ptr and destroy waits for an
// in-flight call before freeing the engine. Java exceptions report errors; no C++ exception
// crosses JNI. Results travel as one little-endian byte array (see QueselOcrResultCodec).

#include <jni.h>

#include "quesel_ocr/quesel_ocr.h"
#include "quesel_jni_strings.h"

#include <atomic>
#include <clocale>
#include <cstdint>
#include <cstring>
#include <exception>
#include <memory>
#include <mutex>
#include <new>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct EngineHandle {
    quesel_ocr::Engine engine;
    quesel_ocr::Options opts;
    quesel_ocr::TessOptions tess;
    std::mutex call_mutex;
};

std::mutex g_handles_mutex;
std::unordered_map<jlong, std::shared_ptr<EngineHandle>> g_handles;
std::atomic<jlong> g_next_id{1};

std::shared_ptr<EngineHandle> acquire(jlong id) {
    if (id <= 0) return nullptr;
    std::lock_guard<std::mutex> lock(g_handles_mutex);
    auto it = g_handles.find(id);
    return it == g_handles.end() ? nullptr : it->second;
}

void throwBadHandle(JNIEnv* env) {
    quesel_jni::throwJava(env, "java/lang/IllegalStateException", "the Quesel OCR engine is closed");
}

void throwIo(JNIEnv* env, const std::string& message) {
    quesel_jni::throwJava(env, "java/io/IOException", message.c_str());
}

void throwIllegalArg(JNIEnv* env, const char* message) {
    quesel_jni::throwJava(env, "java/lang/IllegalArgumentException", message);
}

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

jbyteArray toJavaBytes(JNIEnv* env, const std::vector<uint8_t>& bytes) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(bytes.size()));
    if (arr == nullptr) return nullptr;
    if (!bytes.empty()) {
        env->SetByteArrayRegion(arr, 0, static_cast<jsize>(bytes.size()),
                                reinterpret_cast<const jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return nullptr;
    }
    return arr;
}

jbyteArray runResult(JNIEnv* env, quesel_ocr::ImageResult* res, const std::string& err) {
    if (!err.empty()) {
        throwIo(env, err);
        return nullptr;
    }
    return toJavaBytes(env, encodeResult(*res));
}

}  // namespace

#define QO_TRY try {
#define QO_CATCH(env, value)                                                              \
    } catch (const std::bad_alloc&) {                                                     \
        quesel_jni::throwJava(env, "java/lang/OutOfMemoryError", "quesel-ocr: out of memory"); \
        return value;                                                                     \
    } catch (const std::exception& e) {                                                   \
        quesel_jni::throwCppError(env, "quesel-ocr", e);                                       \
        return value;                                                                     \
    } catch (...) {                                                                       \
        quesel_jni::throwJava(env, "java/lang/IllegalStateException",                     \
                              "quesel-ocr: unknown native error");                             \
        return value;                                                                     \
    }
#define QO_CATCH_VOID(env)                                                                \
    } catch (const std::bad_alloc&) {                                                     \
        quesel_jni::throwJava(env, "java/lang/OutOfMemoryError", "quesel-ocr: out of memory"); \
    } catch (const std::exception& e) {                                                   \
        quesel_jni::throwCppError(env, "quesel-ocr", e);                                       \
    } catch (...) {                                                                       \
        quesel_jni::throwJava(env, "java/lang/IllegalStateException",                     \
                              "quesel-ocr: unknown native error");                             \
    }

extern "C" {

// Registered on whichever Kotlin JNI class this build targets; the host exact-parity build
// uses a second test-only class so both host builds can live in one test JVM.
#ifndef QUESEL_OCR_JNI_CLASS
#define QUESEL_OCR_JNI_CLASS "org/quesel/core/queselocr/QueselOcrJni"
#endif

}  // extern "C"

static jlong JNICALL jniCreate(JNIEnv* env, jclass, jstring profilePath, jstring modelRoot,
                              jint recWorkers, jint bigCores) {
    QO_TRY
    if (profilePath == nullptr || modelRoot == nullptr) {
        throwIllegalArg(env, "profile path and model root are required");
        return 0;
    }
    const std::string profile = quesel_jni::toUtf8(env, profilePath);
    const std::string root = quesel_jni::toUtf8(env, modelRoot);
    if (env->ExceptionCheck()) return 0;
    auto h = std::make_shared<EngineHandle>();
    std::string err = quesel_ocr::load_profile(profile, root, &h->opts, &h->tess);
    if (!err.empty()) {
        throwIo(env, err);
        return 0;
    }
    quesel_ocr::apply_device_defaults(&h->opts);
    if (recWorkers > 0) h->opts.rec_workers = recWorkers;
    if (bigCores > 0) h->opts.big_cores = true;
#ifdef QUESEL_OCR_NO_FP16
    // The exact host parity build links the system OpenCV the reference CLI ran with; the
    // reference was produced with fp16 arithmetic off (see the parity test).
    h->opts.fp16 = false;
#endif
    err = h->engine.init(h->opts);
    if (!err.empty()) {
        throwIo(env, err);
        return 0;
    }
    const jlong id = g_next_id.fetch_add(1);
    {
        std::lock_guard<std::mutex> lock(g_handles_mutex);
        g_handles.emplace(id, std::move(h));
    }
    return id;
    QO_CATCH(env, 0L)
}

static void JNICALL jniReinit(JNIEnv* env, jclass, jlong id) {
    QO_TRY
    auto h = acquire(id);
    if (!h) {
        throwBadHandle(env);
        return;
    }
    std::string err;
    {
        std::lock_guard<std::mutex> lock(h->call_mutex);
        std::vector<std::string> no_args;
        err = quesel_ocr::parse_options(no_args, &h->opts, &h->tess, nullptr);
        if (err.empty()) err = h->engine.init(h->opts);
    }
    if (!err.empty()) throwIo(env, err);
    QO_CATCH_VOID(env)
}

static void JNICALL jniTrim(JNIEnv* env, jclass, jlong id) {
    QO_TRY
    auto h = acquire(id);
    if (!h) {
        throwBadHandle(env);
        return;
    }
    {
        std::lock_guard<std::mutex> lock(h->call_mutex);
        h->engine.trim();
    }
    QO_CATCH_VOID(env)
}

static void JNICALL jniDestroy(JNIEnv* env, jclass, jlong id) {
    QO_TRY
    if (id <= 0) {
        throwBadHandle(env);
        return;
    }
    std::shared_ptr<EngineHandle> h;
    {
        std::lock_guard<std::mutex> lock(g_handles_mutex);
        auto it = g_handles.find(id);
        if (it == g_handles.end()) {
            throwBadHandle(env);
            return;
        }
        h = std::move(it->second);
        g_handles.erase(it);
    }
    // Wait for an in-flight call (if a direct JNI caller raced destroy); the engine is freed
    // when the last shared_ptr goes away, after this lock is released.
    {
        std::lock_guard<std::mutex> lock(h->call_mutex);
    }
    QO_CATCH_VOID(env)
}

static jbyteArray JNICALL jniRunArgb(JNIEnv* env, jclass, jlong id, jintArray argb,
                                    jint width, jint height, jint stridePixels) {
    QO_TRY
    auto h = acquire(id);
    if (!h) {
        throwBadHandle(env);
        return nullptr;
    }
    if (argb == nullptr) {
        throwIllegalArg(env, "ARGB pixels are required");
        return nullptr;
    }
    if (width <= 0 || height <= 0 || stridePixels < width) {
        throwIllegalArg(env, "bad image dimensions or stride");
        return nullptr;
    }
    const jlong need = static_cast<jlong>(height - 1) * stridePixels + width;
    if (env->GetArrayLength(argb) < need) {
        throwIllegalArg(env, "ARGB pixel array is too small for the image size");
        return nullptr;
    }
    std::vector<uint8_t> rgba(static_cast<size_t>(width) * static_cast<size_t>(height) * 4);
    jint* pixels = env->GetIntArrayElements(argb, nullptr);
    if (pixels == nullptr) {
        quesel_jni::throwJava(env, "java/lang/OutOfMemoryError", "quesel-ocr: image copy failed");
        return nullptr;
    }
    for (int y = 0; y < height; ++y) {
        const jint* row = pixels + static_cast<size_t>(y) * static_cast<size_t>(stridePixels);
        uint8_t* dst = rgba.data() + static_cast<size_t>(y) * static_cast<size_t>(width) * 4;
        for (int x = 0; x < width; ++x) {
            const uint32_t p = static_cast<uint32_t>(row[x]);
            dst[x * 4] = static_cast<uint8_t>(p >> 16);
            dst[x * 4 + 1] = static_cast<uint8_t>(p >> 8);
            dst[x * 4 + 2] = static_cast<uint8_t>(p);
            dst[x * 4 + 3] = static_cast<uint8_t>(p >> 24);
        }
    }
    env->ReleaseIntArrayElements(argb, pixels, JNI_ABORT);
    if (env->ExceptionCheck()) return nullptr;
    quesel_ocr::ImageResult res;
    std::string err;
    {
        std::lock_guard<std::mutex> lock(h->call_mutex);
        err = h->engine.run_pixels(rgba.data(), width, height, width * 4,
                                   quesel_ocr::PixelFormat::RGBA8888, &res);
    }
    return runResult(env, &res, err);
    QO_CATCH(env, nullptr)
}

static jbyteArray JNICALL jniRunRgba(JNIEnv* env, jclass, jlong id, jobject buffer,
                                    jint width, jint height, jint strideBytes) {
    QO_TRY
    auto h = acquire(id);
    if (!h) {
        throwBadHandle(env);
        return nullptr;
    }
    if (buffer == nullptr) {
        throwIllegalArg(env, "RGBA buffer is required");
        return nullptr;
    }
    if (width <= 0 || height <= 0 || strideBytes < width * 4) {
        throwIllegalArg(env, "bad image dimensions or stride");
        return nullptr;
    }
    const jlong capacity = env->GetDirectBufferCapacity(buffer);
    uint8_t* data = static_cast<uint8_t*>(env->GetDirectBufferAddress(buffer));
    if (capacity < 0 || data == nullptr) {
        throwIllegalArg(env, "RGBA buffer must be a direct ByteBuffer");
        return nullptr;
    }
    const jlong need = static_cast<jlong>(height - 1) * strideBytes + width * 4;
    if (capacity < need) {
        throwIllegalArg(env, "RGBA buffer is too small for the image size");
        return nullptr;
    }
    quesel_ocr::ImageResult res;
    std::string err;
    {
        std::lock_guard<std::mutex> lock(h->call_mutex);
        err = h->engine.run_pixels(data, width, height, strideBytes,
                                   quesel_ocr::PixelFormat::RGBA8888, &res);
    }
    return runResult(env, &res, err);
    QO_CATCH(env, nullptr)
}

void quesel_ocr_start_omp_anchor();  // quesel_ocr_anchor.cpp

extern "C" {

// The engine parses numbers with strtod/atof (LC_NUMERIC): force "C" so "0.3" parses under a
// comma-decimal desktop locale too. The OpenMP anchor starts here, after dlopen returned.
JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    std::setlocale(LC_NUMERIC, "C");
    quesel_ocr_start_omp_anchor();
    JNIEnv* env = nullptr;
    if (vm == nullptr || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK ||
        env == nullptr)
        return JNI_ERR;
    jclass cls = env->FindClass(QUESEL_OCR_JNI_CLASS);
    if (cls == nullptr) return JNI_ERR;
    static const JNINativeMethod methods[] = {
        {"createNative", "(Ljava/lang/String;Ljava/lang/String;II)J",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniCreate))},
        {"runArgbNative", "(J[IIII)[B",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniRunArgb))},
        {"runRgbaNative", "(JLjava/nio/ByteBuffer;III)[B",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniRunRgba))},
        {"reinitNative", "(J)V",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniReinit))},
        {"trimNative", "(J)V",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniTrim))},
        {"destroyNative", "(J)V",
         reinterpret_cast<void*>(reinterpret_cast<void (*)()>(&jniDestroy))},
    };
    const jint rc = env->RegisterNatives(cls, methods,
                                         static_cast<jint>(sizeof(methods) / sizeof(methods[0])));
    env->DeleteLocalRef(cls);
    return rc == 0 ? JNI_VERSION_1_6 : JNI_ERR;
}

}  // extern "C"
