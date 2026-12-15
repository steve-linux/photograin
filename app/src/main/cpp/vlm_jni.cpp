// SPDX-License-Identifier: GPL-3.0-or-later
// JNI bridge of the photo assistant's model; see data/PhotoAssistant.kt.
#include <android/bitmap.h>
#include <android/log.h>
#include <jni.h>

#include <string>
#include <vector>

#include "vlm.h"

namespace {
constexpr const char *kTag = "PhotograinVlm";

std::string str(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(s, chars);
    return out;
}

/** A Java string from UTF-8 bytes; NewStringUTF wants modified UTF-8, which emoji break. */
jstring jstr(JNIEnv *env, const std::string &utf8) {
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(utf8.size()));
    env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(utf8.size()), reinterpret_cast<const jbyte *>(utf8.data()));
    jclass stringClass = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(stringClass, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto out = static_cast<jstring>(env->NewObject(stringClass, ctor, bytes, charset));
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(stringClass);
    return out;
}
}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_PhotoAssistant_nativeLoad(
        JNIEnv *env, jclass, jstring libDir, jstring model, jstring mmproj, jint threads) {
    pg::loadBackends(str(env, libDir));
    std::string error;
    auto vlm = pg::Vlm::load(str(env, model), str(env, mmproj), threads, &error);
    if (!vlm) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "%s", error.c_str());
        return 0;
    }
    return reinterpret_cast<jlong>(vlm.release());
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_PhotoAssistant_nativeFree(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<pg::Vlm *>(handle);
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_PhotoAssistant_nativeStart(
        JNIEnv *env, jclass, jlong handle, jstring system, jobject bitmap) {
    auto *vlm = reinterpret_cast<pg::Vlm *>(handle);
    AndroidBitmapInfo info;
    if (!vlm || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    void *pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return JNI_FALSE;
    std::vector<uint8_t> rgb(static_cast<size_t>(info.width) * info.height * 3);
    for (uint32_t y = 0; y < info.height; ++y) {
        const auto *row = static_cast<const uint8_t *>(pixels) + static_cast<size_t>(y) * info.stride;
        uint8_t *out = rgb.data() + static_cast<size_t>(y) * info.width * 3;
        for (uint32_t x = 0; x < info.width; ++x) {
            out[x * 3] = row[x * 4];
            out[x * 3 + 1] = row[x * 4 + 1];
            out[x * 3 + 2] = row[x * 4 + 2];
        }
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    vlm->start(str(env, system), rgb.data(), static_cast<int>(info.width), static_cast<int>(info.height));
    return JNI_TRUE;
}

/**
 * Asks [question]; [listener] gets the answer piece by piece through onPiece(String): Boolean,
 * false to stop. Returns the whole answer, or null on an error.
 */
JNIEXPORT jstring JNICALL
Java_io_github_steve_1linux_photograin_data_PhotoAssistant_nativeAsk(
        JNIEnv *env, jclass, jlong handle, jstring question, jint maxTokens, jstring grammar, jobject listener) {
    auto *vlm = reinterpret_cast<pg::Vlm *>(handle);
    if (!vlm) return nullptr;
    jclass cls = env->GetObjectClass(listener);
    jmethodID onPiece = env->GetMethodID(cls, "onPiece", "(Ljava/lang/String;)Z");
    env->DeleteLocalRef(cls);
    if (!onPiece) return nullptr;
    std::string answer;
    bool ok = vlm->ask(str(env, question), maxTokens, [&](const std::string &piece) {
        jstring p = jstr(env, piece);
        jboolean more = env->CallBooleanMethod(listener, onPiece, p);
        env->DeleteLocalRef(p);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            return false;
        }
        return more == JNI_TRUE;
    }, &answer, str(env, grammar));
    if (!ok) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "%s", answer.c_str());
        return nullptr;
    }
    return jstr(env, answer);
}

}  // extern "C"
