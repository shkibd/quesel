// JNI entry points for the bergamot C API, compiled into libbergamot.so next to it.
//
// The app used to call bt_create/bt_translate through JNA and hand the returned char** back with
// JNA's free(): two C runtimes (the JVM's and this library's static libc++) owning the same
// malloc'ed pointer. Returning Java strings from inside the library removes that boundary: all
// strings are copied and freed by the same runtime that allocated them.
//
// Java strings are UTF-16 and the API takes/returns UTF-8, so the shared converters handle
// surrogate pairs instead of relying on JNI's modified UTF-8. Every entry point validates its
// arguments and turns escaping C++ exceptions into Java exceptions.

#include <jni.h>

#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <mutex>
#include <new>
#include <set>
#include <string>
#include <vector>

#include "bergamot_c.h"
#include "quesel_jni_strings.h"

namespace {

// A Java caller can keep a handle after destroy or forge one; the registry turns that into a
// Java exception instead of calling bt_translate/bt_destroy on freed or foreign memory.
std::mutex g_handleMutex;
std::set<void*> g_handles;

void registerHandle(void* handle) {
    std::lock_guard<std::mutex> lock(g_handleMutex);
    g_handles.insert(handle);
}

void* acquireHandle(jlong value) {
    if (value == 0) return nullptr;
    auto* handle = reinterpret_cast<void*>(static_cast<intptr_t>(value));
    std::lock_guard<std::mutex> lock(g_handleMutex);
    return g_handles.count(handle) != 0 ? handle : nullptr;
}

void* unregisterHandle(jlong value) {
    if (value == 0) return nullptr;
    auto* handle = reinterpret_cast<void*>(static_cast<intptr_t>(value));
    std::lock_guard<std::mutex> lock(g_handleMutex);
    return g_handles.erase(handle) != 0 ? handle : nullptr;
}

bool require(JNIEnv* env, jobject value, const char* what) {
    if (value != nullptr) return true;
    quesel_jni::throwJava(env, "java/lang/NullPointerException", what);
    return false;
}

/** At most [maxChars] UTF-8 code points of [text]; Marian's errors can be arbitrarily long. */
std::string limitText(const std::string& text, size_t maxChars) {
    size_t chars = 0;
    for (size_t i = 0; i < text.size(); ++i) {
        // A continuation byte is part of the previous code point; only leading bytes count.
        if ((static_cast<unsigned char>(text[i]) & 0xc0) != 0x80) {
            if (chars == maxChars) return text.substr(0, i);
            ++chars;
        }
    }
    return text;
}

}  // namespace

#define BT_TRY try {
#define BT_CATCH(env, value)                                                              \
    } catch (const std::bad_alloc&) {                                                     \
        quesel_jni::throwJava(env, "java/lang/OutOfMemoryError", "bergamot: out of memory"); \
        return value;                                                                     \
    } catch (const std::exception& e) {                                                   \
        quesel_jni::throwCppError(env, "bergamot", e);                                    \
        return value;                                                                     \
    } catch (...) {                                                                       \
        quesel_jni::throwJava(env, "java/lang/IllegalStateException",                     \
                              "bergamot: unknown native error");                          \
        return value;                                                                     \
    }
#define BT_CATCH_VOID(env)                                                                \
    } catch (const std::bad_alloc&) {                                                     \
        quesel_jni::throwJava(env, "java/lang/OutOfMemoryError", "bergamot: out of memory"); \
    } catch (const std::exception& e) {                                                   \
        quesel_jni::throwCppError(env, "bergamot", e);                                    \
    } catch (...) {                                                                       \
        quesel_jni::throwJava(env, "java/lang/IllegalStateException",                     \
                              "bergamot: unknown native error");                          \
    }

extern "C" {

JNIEXPORT jlong JNICALL Java_org_quesel_ml_BergamotJni_create(JNIEnv* env, jclass, jstring config,
                                                              jint threads) {
    BT_TRY
    if (!require(env, config, "model config path")) return 0;
    const std::string path = quesel_jni::toCString(env, config, "model config path");
    if (env->ExceptionCheck()) return 0;
    if (path.empty()) {
        quesel_jni::throwJava(env, "java/io/IOException", "empty model path");
        return 0;
    }
    char* error = nullptr;
    void* handle = bt_create(path.c_str(), threads, &error);
    if (handle == nullptr) {
        // bt_create allocated this string; free it with the same runtime that made it. Its
        // message already starts with "bt_create: ", so do not add the prefix twice.
        quesel_jni::throwJava(env, "java/io/IOException",
                              error != nullptr ? error : "could not create the model");
        std::free(error);
        return 0;
    }
    registerHandle(handle);
    return static_cast<jlong>(reinterpret_cast<intptr_t>(handle));
    BT_CATCH(env, 0L)
}

JNIEXPORT jobjectArray JNICALL Java_org_quesel_ml_BergamotJni_translate(JNIEnv* env, jclass,
                                                                        jlong handle,
                                                                        jobjectArray texts) {
    BT_TRY
    if (!require(env, texts, "texts")) return nullptr;
    void* model = acquireHandle(handle);
    if (model == nullptr) {
        quesel_jni::throwJava(env, "java/io/IOException", "the model is closed");
        return nullptr;
    }
    const jsize n = env->GetArrayLength(texts);
    jclass stringClass = env->FindClass("java/lang/String");
    if (stringClass == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(n, stringClass, nullptr);
    env->DeleteLocalRef(stringClass);
    if (result == nullptr) return nullptr;
    if (n == 0) return result;

    std::vector<std::string> sources(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) {
        jstring text = static_cast<jstring>(env->GetObjectArrayElement(texts, i));
        if (text != nullptr) {
            sources[static_cast<size_t>(i)] = quesel_jni::toCString(env, text, "text");
            env->DeleteLocalRef(text);
            if (env->ExceptionCheck()) return nullptr;
        }
        if (env->ExceptionCheck()) return nullptr;
    }
    std::vector<const char*> pointers(static_cast<size_t>(n));
    for (jsize i = 0; i < n; ++i) pointers[static_cast<size_t>(i)] = sources[static_cast<size_t>(i)].c_str();

    char** out = nullptr;
    char* error = nullptr;
    if (bt_translate_ex(model, pointers.data(), n, &out, &error) != 0 || out == nullptr) {
        // Keep the engine's own reason, but only its first 200 characters: a parser or model
        // error can carry a whole sentence, and the Java exception ends up in a toast.
        std::string message = error != nullptr ? error : "translation failed";
        std::free(error);
        if (out != nullptr) bt_free_strings(out, n);  // defensive: a failed call returns no array
        quesel_jni::throwJava(env, "java/io/IOException", limitText(message, 200));
        return nullptr;
    }
    for (jsize i = 0; i < n; ++i) {
        jstring translated = quesel_jni::toJava(env, out[i] != nullptr ? out[i] : "",
                                                out[i] != nullptr ? std::strlen(out[i]) : 0);
        if (translated == nullptr) {
            // An OutOfMemoryError is pending. The JVM discards a native method's return value
            // then, and a partly filled array would hide that the call failed: free the whole
            // batch and return null so the Kotlin side sees the failure.
            bt_free_strings(out, n);
            return nullptr;
        }
        env->SetObjectArrayElement(result, i, translated);
        env->DeleteLocalRef(translated);
    }
    bt_free_strings(out, n);  // same runtime as the calloc/malloc inside libbergamot
    return result;
    BT_CATCH(env, nullptr)
}

JNIEXPORT void JNICALL Java_org_quesel_ml_BergamotJni_destroy(JNIEnv* env, jclass, jlong handle) {
    if (handle == 0) return;
    BT_TRY
    void* model = unregisterHandle(handle);
    if (model == nullptr) {
        quesel_jni::throwJava(env, "java/lang/IllegalStateException", "the model is closed");
        return;
    }
    bt_destroy(model);
    BT_CATCH_VOID(env)
}

JNIEXPORT jstring JNICALL Java_org_quesel_ml_BergamotJni_version(JNIEnv* env, jclass) {
    BT_TRY
    const char* version = bt_version();
    if (version == nullptr) return nullptr;
    return quesel_jni::toJava(env, version, std::strlen(version));
    BT_CATCH(env, nullptr)
}

}  // extern "C"

#undef BT_TRY
#undef BT_CATCH
#undef BT_CATCH_VOID
