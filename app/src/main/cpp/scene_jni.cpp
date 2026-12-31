// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between the models of the masks and depth packs (scene.h) and
// io.github.steve_linux.photograin.data.SceneSegmenter and DepthEstimator.
#include <android/bitmap.h>
#include <jni.h>

#include <string>
#include <vector>

#include "jni_memory.h"
#include "scene.h"

using photograin::SceneModel;

namespace {

void throwIo(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

jlong load(JNIEnv* env, jstring param, jstring model, jint size, jfloatArray mean, jfloatArray deviation, jint outputs);
jobjectArray run(JNIEnv* env, jlong handle, jobject input);

}  // namespace

extern "C" {

/**
 * Loads a model from the files [param] and [model] for a [size] square input normalized with
 * [mean] and [deviation], giving [outputs] tensors; returns a handle, or 0 after throwing.
 */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_SceneSegmenter_nativeLoad(
        JNIEnv* env, jobject, jstring param, jstring model, jint size, jfloatArray mean, jfloatArray deviation,
        jint outputs) {
    return load(env, param, model, size, mean, deviation, outputs);
}

JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_DepthEstimator_nativeLoad(
        JNIEnv* env, jobject, jstring param, jstring model, jint size, jfloatArray mean, jfloatArray deviation,
        jint outputs) {
    return load(env, param, model, size, mean, deviation, outputs);
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_SceneSegmenter_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<SceneModel*>(handle);
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_DepthEstimator_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<SceneModel*>(handle);
}

/** The model's outputs for the ARGB_8888 [input], one float array each, or null after throwing. */
JNIEXPORT jobjectArray JNICALL
Java_io_github_steve_1linux_photograin_data_SceneSegmenter_nativeRun(JNIEnv* env, jobject, jlong handle, jobject input) {
    return run(env, handle, input);
}

JNIEXPORT jobjectArray JNICALL
Java_io_github_steve_1linux_photograin_data_DepthEstimator_nativeRun(JNIEnv* env, jobject, jlong handle, jobject input) {
    return run(env, handle, input);
}

}  // extern "C"

namespace {

jlong load(JNIEnv* env, jstring param, jstring model, jint size, jfloatArray mean, jfloatArray deviation, jint outputs) {
    if (env->GetArrayLength(mean) != 3 || env->GetArrayLength(deviation) != 3 || outputs < 1) {
        throwIo(env, "Bad model settings");
        return 0;
    }
    float m[3], d[3];
    env->GetFloatArrayRegion(mean, 0, 3, m);
    env->GetFloatArrayRegion(deviation, 0, 3, d);
    auto* scene = new SceneModel(size, m, d, outputs);
    const char* paramPath = env->GetStringUTFChars(param, nullptr);
    const char* modelPath = env->GetStringUTFChars(model, nullptr);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] { ok = scene->loadFiles(paramPath, modelPath, &error); });
    env->ReleaseStringUTFChars(param, paramPath);
    env->ReleaseStringUTFChars(model, modelPath);
    if (!ok) {
        delete scene;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(scene);
}

jobjectArray run(JNIEnv* env, jlong handle, jobject input) {
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, input, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        throwIo(env, "Expected an ARGB_8888 bitmap");
        return nullptr;
    }
    if (AndroidBitmap_lockPixels(env, input, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "Cannot lock bitmap pixels");
        return nullptr;
    }
    auto* scene = reinterpret_cast<SceneModel*>(handle);
    std::vector<std::vector<float>> outputs;
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = scene->run(static_cast<const uint8_t*>(pixels), static_cast<int>(info.width), static_cast<int>(info.height),
                        static_cast<int>(info.stride), &outputs, &error);
    });
    AndroidBitmap_unlockPixels(env, input);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (!ok) {
        throwIo(env, error);
        return nullptr;
    }
    jclass floatArray = env->FindClass("[F");
    if (floatArray == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(outputs.size()), floatArray, nullptr);
    if (result == nullptr) return nullptr;
    for (size_t k = 0; k < outputs.size(); k++) {
        jfloatArray values = env->NewFloatArray(static_cast<jsize>(outputs[k].size()));
        if (values == nullptr) return nullptr;
        env->SetFloatArrayRegion(values, 0, static_cast<jsize>(outputs[k].size()), outputs[k].data());
        env->SetObjectArrayElement(result, static_cast<jsize>(k), values);
        env->DeleteLocalRef(values);
    }
    return result;
}

}  // namespace
