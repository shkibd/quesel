// JNI text and exception helpers shared by Quesel's native shims (ncnn and bergamot).
//
// Java strings are UTF-16 and the libraries exchange UTF-8, so these converters handle
// surrogate pairs explicitly instead of using JNI's modified UTF-8 (which would corrupt emoji
// and supplementary CJK text). Exceptions are raised by constructing the Java exception with a
// real java.lang.String, because ThrowNew/NewStringUTF only accept modified UTF-8: a model name,
// a path or an OS error can contain arbitrary UTF-8.

#ifndef QUESEL_JNI_STRINGS_H
#define QUESEL_JNI_STRINGS_H

#include <jni.h>

#include <cstdint>
#include <cstring>
#include <exception>
#include <string>
#include <utility>
#include <vector>

namespace quesel_jni {

template <typename Sink>
inline void appendUtf8(Sink& out, uint32_t cp) {
    if (cp <= 0x7f) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7ff) {
        out.push_back(static_cast<char>(0xc0 | (cp >> 6)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else if (cp <= 0xffff) {
        out.push_back(static_cast<char>(0xe0 | (cp >> 12)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    } else {
        out.push_back(static_cast<char>(0xf0 | (cp >> 18)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 12) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | ((cp >> 6) & 0x3f)));
        out.push_back(static_cast<char>(0x80 | (cp & 0x3f)));
    }
}

namespace detail {

/** UTF-8 output that stays on the stack for short strings; spills into a std::string. */
class Utf8Buffer {
public:
    explicit Utf8Buffer(size_t expected) {
        if (expected > kStack) heap_.reserve(expected);
    }
    void push_back(char c) {
        if (heap_.empty() && size_ < kStack) {
            stack_[size_++] = c;
            return;
        }
        if (heap_.empty()) heap_.assign(stack_, stack_ + size_);
        heap_.push_back(c);
    }
    std::string take() {
        if (heap_.empty()) return std::string(stack_, size_);
        return std::move(heap_);
    }

private:
    static constexpr size_t kStack = 256;
    char stack_[kStack];
    size_t size_ = 0;
    std::string heap_;
};

/** UTF-16 output with the same stack-then-heap rule; NewString copies it into the JVM. */
class Utf16Buffer {
public:
    explicit Utf16Buffer(size_t expected) {
        if (expected > kStack) heap_.reserve(expected);
    }
    void push_back(char16_t c) {
        if (heap_.empty() && size_ < kStack) {
            stack_[size_++] = c;
            return;
        }
        if (heap_.empty()) heap_.assign(stack_, stack_ + size_);
        heap_.push_back(c);
    }
    const char16_t* data() const { return heap_.empty() ? stack_ : heap_.data(); }
    size_t size() const { return heap_.empty() ? size_ : heap_.size(); }

private:
    static constexpr size_t kStack = 256;
    char16_t stack_[kStack];
    size_t size_ = 0;
    std::u16string heap_;
};

}  // namespace detail

/** UTF-16 Java string to UTF-8; unpaired surrogates become U+FFFD; null is the empty string. */
inline std::string toUtf8(JNIEnv* env, jstring value) {
    if (value == nullptr) return std::string();
    const jsize length = env->GetStringLength(value);
    // Translation lines and model paths are mostly a few dozen characters: a stack buffer
    // avoids the vector allocation per string, and length*3 bytes still fits for length <= 85.
    constexpr jsize kStackChars = 256;
    jchar stack[kStackChars];
    std::vector<jchar> heap;
    jchar* utf16 = stack;
    if (length > kStackChars) {
        heap.resize(static_cast<size_t>(length));
        utf16 = heap.data();
    }
    env->GetStringRegion(value, 0, length, utf16);
    detail::Utf8Buffer out(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = utf16[static_cast<size_t>(i)];
        if (cp >= 0xd800 && cp <= 0xdbff && i + 1 < length) {
            const uint32_t low = utf16[static_cast<size_t>(i + 1)];
            if (low >= 0xdc00 && low <= 0xdfff) {
                cp = 0x10000 + ((cp - 0xd800) << 10) + (low - 0xdc00);
                ++i;
            } else {
                cp = 0xfffd;
            }
        } else if (cp >= 0xd800 && cp <= 0xdfff) {
            cp = 0xfffd;  // unpaired surrogate
        }
        appendUtf8(out, cp);
    }
    return out.take();
}

/** UTF-8 bytes to a Java string; invalid bytes become U+FFFD. Returns null on OOM. */
inline jstring toJava(JNIEnv* env, const char* data, size_t length) {
    detail::Utf16Buffer utf16(length);
    size_t i = 0;
    while (i < length) {
        const unsigned char b0 = static_cast<unsigned char>(data[i]);
        uint32_t cp;
        size_t width;
        if (b0 < 0x80) {
            cp = b0;
            width = 1;
        } else if ((b0 & 0xe0) == 0xc0) {
            cp = b0 & 0x1f;
            width = 2;
        } else if ((b0 & 0xf0) == 0xe0) {
            cp = b0 & 0x0f;
            width = 3;
        } else if ((b0 & 0xf8) == 0xf0) {
            cp = b0 & 0x07;
            width = 4;
        } else {
            utf16.push_back(0xfffd);
            ++i;
            continue;
        }
        bool valid = i + width <= length;
        for (size_t k = 1; valid && k < width; ++k) {
            const unsigned char b = static_cast<unsigned char>(data[i + k]);
            if ((b & 0xc0) != 0x80) valid = false;
            else cp = (cp << 6) | (b & 0x3f);
        }
        // An overlong form (0xC0 0xAF for '/') is invalid UTF-8: each width has a smallest code point.
        static const uint32_t kMinForWidth[5] = {0, 0, 0x80, 0x800, 0x10000};
        if (!valid || cp < kMinForWidth[width] || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) {
            utf16.push_back(0xfffd);
            ++i;
            continue;
        }
        if (cp <= 0xffff) {
            utf16.push_back(static_cast<char16_t>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<char16_t>(0xd800 + (cp >> 10)));
            utf16.push_back(static_cast<char16_t>(0xdc00 + (cp & 0x3ff)));
        }
        i += width;
    }
    return env->NewString(reinterpret_cast<const jchar*>(utf16.data()), static_cast<jsize>(utf16.size()));
}

inline jstring toJava(JNIEnv* env, const std::string& s) { return toJava(env, s.data(), s.size()); }

/**
 * Raises a Java exception with a message that may be arbitrary UTF-8. Building the message can
 * itself fail under memory pressure; the ASCII fallback keeps the pending exception visible.
 */
inline void throwJava(JNIEnv* env, const char* cls, const char* message) {
    if (env->ExceptionCheck()) return;
    jclass c = env->FindClass(cls);
    if (c == nullptr) return;
    try {
        jstring text = toJava(env, message, std::strlen(message));
        if (text != nullptr) {
            jmethodID ctor = env->GetMethodID(c, "<init>", "(Ljava/lang/String;)V");
            if (ctor != nullptr) {
                jobject exception = env->NewObject(c, ctor, text);
                if (exception != nullptr) {
                    env->Throw(static_cast<jthrowable>(exception));
                    env->DeleteLocalRef(exception);
                }
            }
            env->DeleteLocalRef(text);
        }
    } catch (...) {
        env->ThrowNew(c, "JNI error while building the exception message");
    }
    env->DeleteLocalRef(c);
}

inline void throwJava(JNIEnv* env, const char* cls, const std::string& message) {
    throwJava(env, cls, message.c_str());
}

/**
 * UTF-8 for a C API that takes a null-terminated string: an embedded U+0000 would silently
 * truncate the path or text there, so it is rejected as an IllegalArgumentException instead.
 */
inline std::string toCString(JNIEnv* env, jstring value, const char* what) {
    std::string out = toUtf8(env, value);
    if (out.find('\0') != std::string::npos) {
        throwJava(env, "java/lang/IllegalArgumentException", std::string(what) + " contains a NUL character");
        return std::string();
    }
    return out;
}

/** Turns an escaping C++ exception into an IllegalStateException with its message. */
inline void throwCppError(JNIEnv* env, const char* message, const std::exception& error) {
    try {
        throwJava(env, "java/lang/IllegalStateException", std::string(message) + ": " + error.what());
    } catch (...) {
        throwJava(env, "java/lang/IllegalStateException", message);
    }
}

}  // namespace quesel_jni

#endif  // QUESEL_JNI_STRINGS_H
