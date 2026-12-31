// Lets a run be stopped from Java.
#pragma once

#include <jni.h>

#include <atomic>
#include <mutex>

// Asks a java.util.function.BooleanSupplier whether to stop. The engine asks from its reading
// threads too, before every line, while the thread that came from Java waits for them: so a
// thread the VM does not know is made known to it for the question.
class Cancel {
public:
    Cancel(JNIEnv* env, jobject cancelled) : env_(env) {
        if (cancelled == nullptr || env->GetJavaVM(&vm_) != JNI_OK) return;
        jclass cls = env->GetObjectClass(cancelled);
        ask_ = env->GetMethodID(cls, "getAsBoolean", "()Z");
        env->DeleteLocalRef(cls);
        cancelled_ = env->NewGlobalRef(cancelled);
    }
    ~Cancel() {
        if (thrown_ != nullptr) env_->DeleteGlobalRef(thrown_);
        if (cancelled_ != nullptr) env_->DeleteGlobalRef(cancelled_);
    }
    Cancel(const Cancel&) = delete;
    Cancel& operator=(const Cancel&) = delete;

    bool operator()() {
        // One thread asks at a time; the others go on with the last answer instead of waiting.
        std::unique_lock<std::mutex> lock(mutex_, std::try_to_lock);
        if (stop_ || !lock.owns_lock() || cancelled_ == nullptr || ask_ == nullptr) return stop_;
        JNIEnv* env = nullptr;
        const bool attached = vm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK;
        if (!attached && !attach(&env)) return stop_;
        const bool stop = env->CallBooleanMethod(cancelled_, ask_) == JNI_TRUE;
        if (jthrowable thrown = env->ExceptionOccurred()) {
            env->ExceptionClear();
            thrown_ = static_cast<jthrowable>(env->NewGlobalRef(thrown));
            env->DeleteLocalRef(thrown);
            stop_ = true;
        } else if (stop) {
            stop_ = true;
        }
        if (!attached) vm_->DetachCurrentThread();
        return stop_;
    }

    // After the run, on the thread that came from Java: hands on what the question threw.
    void rethrow() const {
        if (thrown_ != nullptr) env_->Throw(thrown_);
    }

private:
    bool attach(JNIEnv** env) {
#ifdef __ANDROID__
        return vm_->AttachCurrentThread(env, nullptr) == JNI_OK;
#else
        return vm_->AttachCurrentThread(reinterpret_cast<void**>(env), nullptr) == JNI_OK;
#endif
    }

    JNIEnv* const env_; // of the thread that came from Java, and only for it
    JavaVM* vm_ = nullptr;
    jobject cancelled_ = nullptr;
    jmethodID ask_ = nullptr;
    jthrowable thrown_ = nullptr;
    std::mutex mutex_;
    std::atomic<bool> stop_{false};
};
