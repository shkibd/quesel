// Reads a finished run's outputs into the caller's Java arrays (shared by the one-input and the
// several-input entry points).

#include "quesel_ncnn_shim.h"

namespace qn {

jint fillOutputs(JNIEnv* env, NetHandle* net, Run& run, jintArray indices, jobjectArray outData,
                 jintArray outShapes) {
    const jsize count = env->GetArrayLength(indices);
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
}

}  // namespace qn
