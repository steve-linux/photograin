// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between focus_stack and io.github.steve_linux.photograin.data.FocusStacker.
#include <android/bitmap.h>
#include <jni.h>

#include <new>
#include <string>

#include "focus_stack.h"
#include "jni_memory.h"

using photograin::FocusFuser;
using photograin::HdrSource;
using photograin::Similarity;

namespace {

void throwIo(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

/** Locks [bitmap] (ARGB_8888 or RGBA_F16) into [source]; throws and returns false otherwise. */
bool lock(JNIEnv* env, jobject bitmap, HdrSource* source) {
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 && info.format != ANDROID_BITMAP_FORMAT_RGBA_F16) ||
        AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "The photo must be an ARGB_8888 or RGBA_F16 bitmap");
        return false;
    }
    source->pixels = pixels;
    source->width = static_cast<int>(info.width);
    source->height = static_cast<int>(info.height);
    source->stride = static_cast<int>(info.stride);
    source->half = info.format == ANDROID_BITMAP_FORMAT_RGBA_F16;
    return true;
}

}  // namespace

extern "C" {

/** [a, b, tx, ty] mapping [fixed] pixels to [moving] ones (same size), or null if they cannot be lined up. */
JNIEXPORT jfloatArray JNICALL
Java_io_github_steve_1linux_photograin_data_FocusStacker_nativeSimilarity(
        JNIEnv* env, jobject, jobject fixed, jobject moving) {
    HdrSource f, m;
    if (!lock(env, fixed, &f)) return nullptr;
    if (!lock(env, moving, &m)) {
        AndroidBitmap_unlockPixels(env, fixed);
        return nullptr;
    }
    bool same = f.width == m.width && f.height == m.height;
    std::vector<uint8_t> gf, gm;
    bool fits = photograin::fitsInMemory([&] {
        if (!same) return;
        gf = photograin::grayOf(f);
        gm = photograin::grayOf(m);
    });
    AndroidBitmap_unlockPixels(env, moving);
    AndroidBitmap_unlockPixels(env, fixed);
    if (!same) {
        throwIo(env, "The photos must have the same size");
        return nullptr;
    }
    Similarity s;
    bool found = false;
    fits = fits && photograin::fitsInMemory([&] {
        found = photograin::estimateSimilarity(gf, gm, f.width, f.height, &s);
    });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (!found) return nullptr;
    float v[4] = {s.a, s.b, s.tx, s.ty};
    jfloatArray array = env->NewFloatArray(4);
    if (array != nullptr) env->SetFloatArrayRegion(array, 0, 4, v);
    return array;
}

JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_FocusStacker_nativeCreate(JNIEnv* env, jobject, jint width, jint height) {
    try {
        return reinterpret_cast<jlong>(new FocusFuser(width, height));
    } catch (const std::bad_alloc&) {
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the focus stack");
        return 0;
    }
}

/** Adds [frame], sampled at [a, b, tx, ty] of output pixel + (cropX, cropY). */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_FocusStacker_nativeAdd(
        JNIEnv* env, jobject, jlong handle, jobject frame, jfloat a, jfloat b, jfloat tx, jfloat ty, jint cropX,
        jint cropY) {
    auto* fuser = reinterpret_cast<FocusFuser*>(handle);
    HdrSource s;
    if (fuser == nullptr || !lock(env, frame, &s)) return;
    try {
        fuser->add(s, Similarity{a, b, tx, ty}, cropX, cropY);
    } catch (const std::bad_alloc&) {
        AndroidBitmap_unlockPixels(env, frame);
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the focus stack");
        return;
    }
    AndroidBitmap_unlockPixels(env, frame);
}

/** Writes the merge into [output] (ARGB_8888 of the size given to nativeCreate). */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_FocusStacker_nativeFinish(
        JNIEnv* env, jobject, jlong handle, jobject output) {
    auto* fuser = reinterpret_cast<FocusFuser*>(handle);
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (fuser == nullptr || AndroidBitmap_getInfo(env, output, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        AndroidBitmap_lockPixels(env, output, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "The output bitmap does not match the stack");
        return;
    }
    const bool fits = photograin::fitsInMemory([&] {
        fuser->finish(static_cast<uint8_t*>(pixels), static_cast<int>(info.stride));
    });
    AndroidBitmap_unlockPixels(env, output);
    if (!fits) photograin::throwOutOfMemory(env);
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_FocusStacker_nativeRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<FocusFuser*>(handle);
}

}  // extern "C"
