// JNI entry points of Quesel's ncnn shim (see quesel_ncnn_shim.h for the library layout).
//
// One forward pass copies the input tensor's planes once from the caller's float[] into the
// ncnn::Mat (ncnn pads every channel to 16 bytes). Recognition also performs the CTC greedy
// argmax on the Mat and returns only the per-step class ids and scores, so a steps x classes
// tensor no longer crosses the JNI boundary.
//
// Every entry point validates its Java arguments and its handle, and no C++ exception may unwind
// through the JNI boundary: both become a Java exception instead.

#include "quesel_ncnn_shim.h"

#include <cstdint>
#include <cstdlib>
#include <exception>
#include <memory>
#include <new>
#include <string>
#include <vector>

using namespace qn;

// bionic's mallopt(M_PURGE) hands freed pages back to the system; glibc has mallopt but no
// M_PURGE, so the call is a harmless no-op there. Weak so a libc without it still loads.
extern "C" int mallopt(int param, int value) __attribute__((weak));

namespace {

constexpr size_t kScratchResetBytes = 4u << 20;

bool require(JNIEnv* env, jobject value, const char* what) {
    if (value != nullptr) return true;
    throwJava(env, "java/lang/NullPointerException", what);
    return false;
}

/** Creates the ncnn net and the option kept on the handle; false means allocation failed. */
bool createNet(NetHandle* h, jint threads, jboolean fp16Arith, jboolean fp16Storage) {
    h->threads = threads > 0 ? threads : 1;
    h->net = a.ncnn_net_create();
    if (h->net == nullptr) return false;
    ncnn_option_t opt = a.ncnn_option_create();
    if (opt != nullptr) {
        // Kept for the life of the handle: the safe option Net::clear sees at close. The fp16
        // knobs must match the run options: ncnn packs the loaded weights according to them, and
        // leaving the defaults (fp16 on) makes the fp32 fixture models compute differently.
        h->base = opt;
        a.ncnn_option_set_num_threads(opt, h->threads);
        a.ncnn_option_set_use_fp16_arithmetic(opt, fp16Arith != JNI_FALSE ? 1 : 0);
        a.ncnn_option_set_use_fp16_storage(opt, fp16Storage != JNI_FALSE ? 1 : 0);
        a.ncnn_option_set_use_fp16_packed(opt, fp16Storage != JNI_FALSE ? 1 : 0);
        a.ncnn_option_set_use_local_pool_allocator(opt, 0);
        a.ncnn_net_set_option(h->net, opt);
    }
    return true;
}

/** Loads [binPath], records the input/output names and registers the handle. */
bool loadModel(NetHandle* h, const std::string& binPath) {
    if (a.ncnn_net_load_model(h->net, binPath.c_str()) != 0) return false;
    const char* input = a.ncnn_net_get_input_name(h->net, 0);
    h->input = input != nullptr ? input : "";
    const int count = a.ncnn_net_get_output_count(h->net);
    for (int i = 0; i < count; ++i) {
        const char* name = a.ncnn_net_get_output_name(h->net, i);
        h->outputs.emplace_back(name != nullptr ? name : "");
    }
    registerHandle(h);
    return true;
}

}  // namespace

// Returning Java exceptions from the catch blocks is deliberate: the JNI spec does not allow a
// C++ exception to leave a native method.
#define QN_TRY try {
#define QN_CATCH(env, value)                                                              \
    } catch (const std::bad_alloc&) {                                                     \
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn: out of memory");              \
        return value;                                                                     \
    } catch (const std::exception& e) {                                                   \
        quesel_jni::throwCppError(env, "ncnn", e);                                        \
        return value;                                                                     \
    } catch (...) {                                                                       \
        throwJava(env, "java/lang/IllegalStateException", "ncnn: unknown native error");  \
        return value;                                                                     \
    }
#define QN_CATCH_VOID(env)                                                               \
    } catch (const std::bad_alloc&) {                                                    \
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn: out of memory");             \
    } catch (const std::exception& e) {                                                  \
        quesel_jni::throwCppError(env, "ncnn", e);                                       \
    } catch (...) {                                                                      \
        throwJava(env, "java/lang/IllegalStateException", "ncnn: unknown native error"); \
    }

extern "C" {

JNIEXPORT void JNICALL Java_org_quesel_core_ocr_NcnnJni_load(JNIEnv* env, jclass, jstring path) {
    QN_TRY
    const std::string name = quesel_jni::toCString(env, path, "library path");  // null means "by name"
    if (env->ExceptionCheck()) return;
    loadApi(env, name.c_str());
    QN_CATCH_VOID(env)
}

JNIEXPORT jlong JNICALL Java_org_quesel_core_ocr_NcnnJni_netCreate(JNIEnv* env, jclass,
                                                                   jstring param, jstring bin,
                                                                   jint threads, jboolean fp16Arith,
                                                                   jboolean fp16Storage) {
    QN_TRY
    if (!require(env, param, "model param path") || !require(env, bin, "model bin path")) return 0;
    if (a.ncnn_net_create == nullptr) {
        throwJava(env, "java/lang/UnsatisfiedLinkError", "ncnn is not loaded");
        return 0;
    }
    std::unique_ptr<NetHandle> h(new (std::nothrow) NetHandle());
    if (h == nullptr) {
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn net handle");
        return 0;
    }
    if (!createNet(h.get(), threads, fp16Arith, fp16Storage)) return 0;
    const std::string paramPath = quesel_jni::toCString(env, param, "model param path");
    if (env->ExceptionCheck()) return 0;
    const std::string binPath = quesel_jni::toCString(env, bin, "model bin path");
    if (env->ExceptionCheck()) return 0;
    if (a.ncnn_net_load_param(h->net, paramPath.c_str()) != 0 ||
        !loadModel(h.get(), binPath)) {
        return 0;  // the unique_ptr destroys the half-loaded net and the base option
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(h.release()));
    QN_CATCH(env, 0L)
}

// Same as netCreate, but the param text comes from memory (the app's bundled rewrites are read
// from the APK, hashed there and never written to storage). ncnn's memory reader requires a
// null-terminated text, so the bytes get one extra zero; the bin stays a file.
JNIEXPORT jlong JNICALL Java_org_quesel_core_ocr_NcnnJni_netCreateFromMemory(
    JNIEnv* env, jclass, jbyteArray param, jstring bin, jint threads, jboolean fp16Arith,
    jboolean fp16Storage) {
    QN_TRY
    if (!require(env, param, "model param bytes") || !require(env, bin, "model bin path")) return 0;
    if (a.ncnn_net_create == nullptr) {
        throwJava(env, "java/lang/UnsatisfiedLinkError", "ncnn is not loaded");
        return 0;
    }
    std::unique_ptr<NetHandle> h(new (std::nothrow) NetHandle());
    if (h == nullptr) {
        throwJava(env, "java/lang/OutOfMemoryError", "ncnn net handle");
        return 0;
    }
    if (!createNet(h.get(), threads, fp16Arith, fp16Storage)) return 0;
    const jsize size = env->GetArrayLength(param);
    std::vector<unsigned char> text(static_cast<size_t>(size) + 1, 0);
    if (size > 0) {
        env->GetByteArrayRegion(param, 0, size, reinterpret_cast<jbyte*>(text.data()));
        if (env->ExceptionCheck()) return 0;
    }
    const std::string binPath = quesel_jni::toCString(env, bin, "model bin path");
    if (env->ExceptionCheck()) return 0;
    if (a.ncnn_net_load_param_memory(h->net, reinterpret_cast<const char*>(text.data())) != 0 ||
        !loadModel(h.get(), binPath)) {
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<intptr_t>(h.release()));
    QN_CATCH(env, 0L)
}

JNIEXPORT jobjectArray JNICALL Java_org_quesel_core_ocr_NcnnJni_netOutputNames(JNIEnv* env, jclass,
                                                                              jlong value) {
    QN_TRY
    if (value == 0) return nullptr;  // the null handle has no names, as documented
    NetHandle* h = acquireHandle(value);
    if (h == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "the network is closed");
        return nullptr;
    }
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(h->outputs.size()), stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (result == nullptr) return nullptr;
    for (jsize i = 0; i < static_cast<jsize>(h->outputs.size()); ++i) {
        jstring name = quesel_jni::toJava(env, h->outputs[static_cast<size_t>(i)]);
        if (name == nullptr) return nullptr;
        env->SetObjectArrayElement(result, i, name);
        env->DeleteLocalRef(name);
    }
    return result;
    QN_CATCH(env, nullptr)
}

JNIEXPORT void JNICALL Java_org_quesel_core_ocr_NcnnJni_netDestroy(JNIEnv* env, jclass, jlong value) {
    if (value == 0) return;  // the null handle is a documented no-op
    QN_TRY
    NetHandle* h = unregisterHandle(value);
    if (h == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "the network is closed");
        return;
    }
    delete h;
    QN_CATCH_VOID(env)
}

// Runs the network and fills outData[i] / outShapes[i * 5..] for every index in indices.
JNIEXPORT jint JNICALL Java_org_quesel_core_ocr_NcnnJni_run(JNIEnv* env, jclass, jlong value,
                                                            jfloatArray input, jint c, jint h,
                                                            jint w, jboolean fp16Arith,
                                                            jboolean fp16Storage, jintArray indices,
                                                            jobjectArray outData, jintArray outShapes) {
    QN_TRY
    NetHandle* net = acquireHandle(value);
    if (net == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "the network is closed");
        return -1;
    }
    if (!require(env, input, "input tensor") || !require(env, indices, "output indices") ||
        !require(env, outData, "output arrays") || !require(env, outShapes, "output shapes")) {
        return -1;
    }
    const jsize count = env->GetArrayLength(indices);
    if (count <= 0 || env->GetArrayLength(outData) < count ||
        env->GetArrayLength(outShapes) < count * 5) {
        throwJava(env, "java/lang/IllegalArgumentException", "ncnn output arrays are too small");
        return -1;
    }
    Run run;
    if (!prepareInput(env, run, input, c, h, w) ||
        !makeExtractor(env, net, run, fp16Arith, fp16Storage, false) || !forward(env, net, run)) {
        return -1;
    }
    jint* ids = env->GetIntArrayElements(indices, nullptr);
    jint* shapes = env->GetIntArrayElements(outShapes, nullptr);
    if (ids == nullptr || shapes == nullptr) {
        if (ids != nullptr) env->ReleaseIntArrayElements(indices, ids, JNI_ABORT);
        if (shapes != nullptr) env->ReleaseIntArrayElements(outShapes, shapes, JNI_ABORT);
        return -1;
    }
    jint done = 0;
    for (jsize i = 0; i < count && !env->ExceptionCheck(); ++i) {
        const jint index = ids[i];
        if (index < 0 || static_cast<size_t>(index) >= net->outputs.size()) {
            throwJava(env, "java/lang/IllegalArgumentException", "ncnn output index out of range");
            break;
        }
        MatGuard out;
        if (a.ncnn_extractor_extract(run.extractor.ex, net->outputs[static_cast<size_t>(index)].c_str(),
                                     &out.mat) != 0) {
            throwJava(env, "java/io/IOException", "ncnn inference failed");
            break;
        }
        jfloatArray array = readOutput(env, out.mat, shapes + i * 5);
        if (array == nullptr) break;
        env->SetObjectArrayElement(outData, i, array);
        env->DeleteLocalRef(array);
        ++done;
    }
    env->ReleaseIntArrayElements(indices, ids, JNI_ABORT);
    env->ReleaseIntArrayElements(outShapes, shapes, 0);
    return done;
    QN_CATCH(env, -1)
}

// Runs a network with several named inputs (the outline decoder takes five). inShapes holds
// [dims, c, h, w] per input; outputs are filled as in run().
JNIEXPORT jint JNICALL Java_org_quesel_core_ocr_NcnnJni_runInputs(JNIEnv* env, jclass, jlong value,
                                                                  jobjectArray inNames, jobjectArray inputs,
                                                                  jintArray inShapes, jboolean fp16Arith,
                                                                  jboolean fp16Storage, jintArray indices,
                                                                  jobjectArray outData, jintArray outShapes) {
    QN_TRY
    NetHandle* net = acquireHandle(value);
    if (net == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "the network is closed");
        return -1;
    }
    if (!require(env, inNames, "input names") || !require(env, inputs, "input tensors") ||
        !require(env, inShapes, "input shapes") || !require(env, indices, "output indices") ||
        !require(env, outData, "output arrays") || !require(env, outShapes, "output shapes")) {
        return -1;
    }
    const jsize nIn = env->GetArrayLength(inNames);
    const jsize count = env->GetArrayLength(indices);
    if (nIn <= 0 || env->GetArrayLength(inputs) < nIn || env->GetArrayLength(inShapes) < nIn * 4 ||
        count <= 0 || env->GetArrayLength(outData) < count || env->GetArrayLength(outShapes) < count * 5) {
        throwJava(env, "java/lang/IllegalArgumentException", "ncnn input or output arrays are too small");
        return -1;
    }
    Run run;
    if (!makeExtractor(env, net, run, fp16Arith, fp16Storage, false)) return -1;
    std::vector<MatGuard> mats(static_cast<size_t>(nIn));
    std::vector<jint> dims(static_cast<size_t>(nIn) * 4);
    env->GetIntArrayRegion(inShapes, 0, nIn * 4, dims.data());
    if (env->ExceptionCheck()) return -1;
    for (jsize i = 0; i < nIn; ++i) {
        auto name = static_cast<jstring>(env->GetObjectArrayElement(inNames, i));
        auto data = static_cast<jfloatArray>(env->GetObjectArrayElement(inputs, i));
        const std::string n = name != nullptr ? utf8(env, name) : std::string();
        const jint* d = dims.data() + static_cast<size_t>(i) * 4;
        const bool ok = name != nullptr && prepareMat(env, mats[static_cast<size_t>(i)], data, d[0], d[1], d[2], d[3]);
        if (name != nullptr) env->DeleteLocalRef(name);
        if (data != nullptr) env->DeleteLocalRef(data);
        if (!ok) {
            if (!env->ExceptionCheck()) throwJava(env, "java/lang/NullPointerException", "ncnn input name");
            return -1;
        }
        if (a.ncnn_extractor_input(run.extractor.ex, n.c_str(), mats[static_cast<size_t>(i)].mat) != 0) {
            throwJava(env, "java/io/IOException", "ncnn input failed");
            return -1;
        }
    }
    jint* ids = env->GetIntArrayElements(indices, nullptr);
    jint* shapes = env->GetIntArrayElements(outShapes, nullptr);
    if (ids == nullptr || shapes == nullptr) {
        if (ids != nullptr) env->ReleaseIntArrayElements(indices, ids, JNI_ABORT);
        if (shapes != nullptr) env->ReleaseIntArrayElements(outShapes, shapes, JNI_ABORT);
        return -1;
    }
    jint done = 0;
    for (jsize i = 0; i < count && !env->ExceptionCheck(); ++i) {
        const jint index = ids[i];
        if (index < 0 || static_cast<size_t>(index) >= net->outputs.size()) {
            throwJava(env, "java/lang/IllegalArgumentException", "ncnn output index out of range");
            break;
        }
        MatGuard out;
        if (a.ncnn_extractor_extract(run.extractor.ex, net->outputs[static_cast<size_t>(index)].c_str(),
                                     &out.mat) != 0) {
            throwJava(env, "java/io/IOException", "ncnn inference failed");
            break;
        }
        jfloatArray array = readOutput(env, out.mat, shapes + i * 5);
        if (array == nullptr) break;
        env->SetObjectArrayElement(outData, i, array);
        env->DeleteLocalRef(array);
        ++done;
    }
    env->ReleaseIntArrayElements(indices, ids, JNI_ABORT);
    env->ReleaseIntArrayElements(outShapes, shapes, 0);
    return done;
    QN_CATCH(env, -1)
}

// Recognition in one call: forward, greedy CTC argmax on the Mat, per-step ids and scores out.
// Returns the number of steps, or -steps when the caller's arrays are smaller than the output
// (the caller grows them and calls again). The steps x classes tensor stays in native memory.
JNIEXPORT jint JNICALL Java_org_quesel_core_ocr_NcnnJni_classify(JNIEnv* env, jclass, jlong value,
                                                                 jfloatArray input, jint c, jint h,
                                                                 jint w, jboolean fp16Arith,
                                                                 jboolean fp16Storage,
                                                                 jintArray ids, jfloatArray scores) {
    QN_TRY
    NetHandle* net = acquireHandle(value);
    if (net == nullptr) {
        throwJava(env, "java/lang/IllegalStateException", "the network is closed");
        return -1;
    }
    if (net->outputs.empty()) {
        throwJava(env, "java/lang/IllegalStateException", "the network has no output");
        return -1;
    }
    if (!require(env, input, "input tensor") || !require(env, ids, "class ids") ||
        !require(env, scores, "class scores")) {
        return -1;
    }
    int result = -1;
    bool large = false;
    {
        Run run;
        if (!prepareInput(env, run, input, c, h, w) ||
            !makeExtractor(env, net, run, fp16Arith, fp16Storage, true) || !forward(env, net, run)) {
            return -1;
        }
        MatGuard out;
        if (a.ncnn_extractor_extract(run.extractor.ex, net->outputs[0].c_str(), &out.mat) != 0) {
            throwJava(env, "java/io/IOException", "ncnn inference failed");
            return -1;
        }
        const int dims = a.ncnn_mat_get_dims(out.mat);
        const int steps = a.ncnn_mat_get_h(out.mat);
        const int classes = a.ncnn_mat_get_w(out.mat);
        if (dims != 2 || steps <= 0 || classes <= 0) {
            throwJava(env, "java/lang/IllegalStateException", "unexpected recognition output shape");
            return -1;
        }
        const float* data = static_cast<const float*>(a.ncnn_mat_get_data(out.mat));
        if (data == nullptr) {
            throwJava(env, "java/lang/IllegalStateException", "unexpected recognition output shape");
            return -1;
        }
        large = static_cast<size_t>(steps) * static_cast<size_t>(classes) * sizeof(float) >
                kScratchResetBytes;
        if (env->GetArrayLength(ids) < steps || env->GetArrayLength(scores) < steps) {
            result = -steps;
        } else {
            jint* idBuf = env->GetIntArrayElements(ids, nullptr);
            jfloat* scoreBuf = env->GetFloatArrayElements(scores, nullptr);
            if (idBuf == nullptr || scoreBuf == nullptr) {
                if (idBuf != nullptr) env->ReleaseIntArrayElements(ids, idBuf, JNI_ABORT);
                if (scoreBuf != nullptr) env->ReleaseFloatArrayElements(scores, scoreBuf, JNI_ABORT);
                return -1;
            }
            for (int t = 0; t < steps; ++t) {
                argmaxRow(data + static_cast<size_t>(t) * classes, classes, idBuf + t, scoreBuf + t);
            }
            env->ReleaseIntArrayElements(ids, idBuf, 0);
            env->ReleaseFloatArrayElements(scores, scoreBuf, 0);
            result = steps;
        }
    }
    // The run, extractor and output Mat are gone; the net's option was restored to base when
    // the extractor was created, so the scratch can be dropped without leaving a dangling option.
    if (large) resetThreadScratch();
    return result;
    QN_CATCH(env, -1)
}

JNIEXPORT void JNICALL Java_org_quesel_core_ocr_NcnnJni_powersave(JNIEnv* env, jclass, jint mode) {
    QN_TRY
    if (a._ZN4ncnn17set_cpu_powersaveEi != nullptr) a._ZN4ncnn17set_cpu_powersaveEi(mode);
    QN_CATCH_VOID(env)
}

JNIEXPORT jint JNICALL Java_org_quesel_core_ocr_NcnnJni_bigCores(JNIEnv* env, jclass) {
    QN_TRY
    return a._ZN4ncnn17get_big_cpu_countEv != nullptr ? a._ZN4ncnn17get_big_cpu_countEv() : 0;
    QN_CATCH(env, 0)
}

JNIEXPORT void JNICALL Java_org_quesel_core_ocr_NcnnJni_purge(JNIEnv* env, jclass) {
    QN_TRY
    if (mallopt != nullptr) mallopt(-101, 0);  // M_PURGE; see the declaration above
    QN_CATCH_VOID(env)
}

}  // extern "C"

#undef QN_TRY
#undef QN_CATCH
#undef QN_CATCH_VOID
