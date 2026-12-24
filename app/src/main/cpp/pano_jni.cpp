// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between pano_stitch and io.github.steve_linux.photograin.data.PanoramaStitcher.
// The alignment travels as doubles and the layout as ints, in the order PanoramaPlan reads them.
#include <android/bitmap.h>
#include <jni.h>
#include <unistd.h>

#include <cstdio>
#include <string>
#include <vector>

#include "lens_undistort.h"
#include "pano_dng.h"
#include "pano_stitch.h"

using photograin::PanoAlignment;
using photograin::PanoBlender;
using photograin::PanoLayout;
using photograin::PanoProgress;
using photograin::PanoProjection;
using photograin::PanoSource;

namespace {

constexpr int HEADER = 5;      // focal, reference, pairs, error, count
constexpr int PER_CAMERA = 13;  // used, rotation[9], gain[3]
constexpr int LAYOUT = 9;       // projection, frame width, frame height, x, y, width, height, too wide, cropped

void throwIo(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

/** Locks [bitmap]; on failure throws and returns false. */
bool lock(JNIEnv* env, jobject bitmap, PanoSource* source) {
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 && info.format != ANDROID_BITMAP_FORMAT_RGBA_F16) ||
        AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "The photos must be ARGB_8888 or RGBA_F16 bitmaps");
        return false;
    }
    source->pixels = pixels;
    source->width = static_cast<int>(info.width);
    source->height = static_cast<int>(info.height);
    source->stride = static_cast<int>(info.stride);
    source->half = info.format == ANDROID_BITMAP_FORMAT_RGBA_F16;
    return true;
}

PanoProgress progressOf(JNIEnv* env, jobject listener) {
    if (listener == nullptr) return nullptr;
    jclass cls = env->GetObjectClass(listener);
    jmethodID method = env->GetMethodID(cls, "onProgress", "(F)Z");
    return [env, listener, method](float fraction) {
        jboolean go = env->CallBooleanMethod(listener, method, fraction);
        if (env->ExceptionCheck()) return false;
        return go == JNI_TRUE;
    };
}

bool readAlignment(JNIEnv* env, jdoubleArray array, PanoAlignment* a) {
    jsize length = array == nullptr ? 0 : env->GetArrayLength(array);
    std::vector<jdouble> v(length);
    if (length > 0) env->GetDoubleArrayRegion(array, 0, length, v.data());
    if (length < HEADER || length != HEADER + PER_CAMERA * static_cast<int>(v[4])) {
        throwIo(env, "Malformed panorama alignment");
        return false;
    }
    a->focal = v[0];
    a->reference = static_cast<int>(v[1]);
    a->pairs = static_cast<int>(v[2]);
    a->error = v[3];
    int n = static_cast<int>(v[4]);
    a->cameras.assign(n, photograin::PanoCamera());
    for (int i = 0; i < n; ++i) {
        const jdouble* c = &v[HEADER + PER_CAMERA * i];
        a->cameras[i].used = c[0] != 0;
        for (int k = 0; k < 9; ++k) a->cameras[i].rotation[k] = c[1 + k];
        for (int k = 0; k < 3; ++k) a->cameras[i].gain[k] = static_cast<float>(c[10 + k]);
    }
    return true;
}

bool readLayout(JNIEnv* env, jintArray array, PanoLayout* l) {
    if (array == nullptr || env->GetArrayLength(array) != LAYOUT) {
        throwIo(env, "Malformed panorama layout");
        return false;
    }
    jint v[LAYOUT];
    env->GetIntArrayRegion(array, 0, LAYOUT, v);
    l->projection = static_cast<PanoProjection>(v[0]);
    l->frameWidth = v[1];
    l->frameHeight = v[2];
    l->x = v[3];
    l->y = v[4];
    l->width = v[5];
    l->height = v[6];
    l->tooWide = v[7] != 0;
    l->cropped = v[8] != 0;
    return l->width > 0 && l->height > 0 && l->frameWidth > 0 && l->frameHeight > 0;
}

}  // namespace

extern "C" {

/** Aligns the shots; returns the alignment, or null if cancelled. */
JNIEXPORT jdoubleArray JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeAlign(
        JNIEnv* env, jobject, jobjectArray frames, jdoubleArray focalHints, jobject listener) {
    jsize n = env->GetArrayLength(frames);
    std::vector<jobject> bitmaps;
    std::vector<PanoSource> sources;
    for (jsize i = 0; i < n; ++i) {
        jobject bitmap = env->GetObjectArrayElement(frames, i);
        PanoSource s;
        if (!lock(env, bitmap, &s)) {
            for (jobject b : bitmaps) AndroidBitmap_unlockPixels(env, b);
            return nullptr;
        }
        bitmaps.push_back(bitmap);
        sources.push_back(s);
    }
    std::vector<double> hints(n, 0.0);
    if (focalHints != nullptr && env->GetArrayLength(focalHints) == n) {
        env->GetDoubleArrayRegion(focalHints, 0, n, hints.data());
    }
    PanoAlignment a;
    bool done = photograin::alignPanorama(sources, hints, &a, progressOf(env, listener));
    for (jobject b : bitmaps) AndroidBitmap_unlockPixels(env, b);
    if (!done || env->ExceptionCheck()) return nullptr;
    std::vector<jdouble> v = {a.focal, static_cast<double>(a.reference), static_cast<double>(a.pairs), a.error,
                              static_cast<double>(n)};
    for (const auto& c : a.cameras) {
        v.push_back(c.used ? 1 : 0);
        for (double r : c.rotation) v.push_back(r);
        for (float g : c.gain) v.push_back(g);
    }
    jdoubleArray out = env->NewDoubleArray(static_cast<jsize>(v.size()));
    if (out != nullptr) env->SetDoubleArrayRegion(out, 0, static_cast<jsize>(v.size()), v.data());
    return out;
}

/** Sizes the panorama; null if there is nothing to stitch. */
JNIEXPORT jintArray JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeLayout(
        JNIEnv* env, jobject, jdoubleArray alignment, jint frameWidth, jint frameHeight, jint projection, jboolean crop) {
    PanoAlignment a;
    if (!readAlignment(env, alignment, &a)) return nullptr;
    PanoLayout l;
    if (!photograin::layoutPanorama(a, frameWidth, frameHeight, static_cast<PanoProjection>(projection),
                                    crop == JNI_TRUE, &l)) {
        return nullptr;
    }
    jint v[LAYOUT] = {static_cast<jint>(l.projection), l.frameWidth, l.frameHeight, l.x, l.y, l.width, l.height,
                      l.tooWide ? 1 : 0, l.cropped ? 1 : 0};
    jintArray out = env->NewIntArray(LAYOUT);
    if (out != nullptr) env->SetIntArrayRegion(out, 0, LAYOUT, v);
    return out;
}

JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeBlenderCreate(
        JNIEnv* env, jobject, jdoubleArray alignment, jintArray layout) {
    PanoAlignment a;
    PanoLayout l;
    if (!readAlignment(env, alignment, &a)) return 0;
    if (!readLayout(env, layout, &l)) {
        if (!env->ExceptionCheck()) throwIo(env, "Empty panorama");
        return 0;
    }
    try {
        return reinterpret_cast<jlong>(new PanoBlender(a, l));
    } catch (const std::bad_alloc&) {
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the panorama");
        return 0;
    }
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeBlenderAdd(
        JNIEnv* env, jobject, jlong handle, jint index, jobject frame, jobject listener) {
    auto* blender = reinterpret_cast<PanoBlender*>(handle);
    if (blender == nullptr) return JNI_FALSE;
    PanoSource s;
    if (!lock(env, frame, &s)) return JNI_FALSE;
    bool done;
    try {
        done = blender->add(index, s, progressOf(env, listener));
    } catch (const std::bad_alloc&) {
        AndroidBitmap_unlockPixels(env, frame);
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the panorama");
        return JNI_FALSE;
    }
    AndroidBitmap_unlockPixels(env, frame);
    return done ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeBlenderFinish(
        JNIEnv* env, jobject, jlong handle, jobject output, jobject listener) {
    auto* blender = reinterpret_cast<PanoBlender*>(handle);
    if (blender == nullptr) return JNI_FALSE;
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, output, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || static_cast<int>(info.width) != blender->width() ||
        static_cast<int>(info.height) != blender->height() ||
        AndroidBitmap_lockPixels(env, output, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "The output bitmap does not match the panorama");
        return JNI_FALSE;
    }
    bool done;
    try {
        done = blender->finish(static_cast<uint8_t*>(pixels), static_cast<int>(info.stride), progressOf(env, listener));
    } catch (const std::bad_alloc&) {
        AndroidBitmap_unlockPixels(env, output);
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the panorama");
        return JNI_FALSE;
    }
    AndroidBitmap_unlockPixels(env, output);
    return done ? JNI_TRUE : JNI_FALSE;
}

/**
 * Finishes the panorama of linear shots straight into a 16-bit linear DNG on file descriptor
 * [fd], which stays the caller's to close. False if cancelled or a write failed.
 */
JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeBlenderFinishDng(
        JNIEnv* env, jobject, jlong handle, jint fd, jstring make, jstring model, jobject listener) {
    auto* blender = reinterpret_cast<PanoBlender*>(handle);
    if (blender == nullptr) return JNI_FALSE;
    const int own = dup(fd);
    std::FILE* file = own >= 0 ? fdopen(own, "wb") : nullptr;
    if (file == nullptr) {
        if (own >= 0) close(own);
        throwIo(env, "Cannot write the DNG");
        return JNI_FALSE;
    }
    auto text = [env](jstring s) {
        std::string out;
        if (s == nullptr) return out;
        const char* chars = env->GetStringUTFChars(s, nullptr);
        if (chars != nullptr) {
            out = chars;
            env->ReleaseStringUTFChars(s, chars);
        }
        return out;
    };
    const std::string makeText = text(make), modelText = text(model);
    bool done;
    try {
        done = photograin::writePanoramaDng(file, *blender, makeText.c_str(), modelText.c_str(),
                                            progressOf(env, listener));
    } catch (const std::bad_alloc&) {
        std::fclose(file);
        jclass cls = env->FindClass("java/lang/OutOfMemoryError");
        if (cls != nullptr) env->ThrowNew(cls, "Not enough memory for the panorama");
        return JNI_FALSE;
    }
    if (std::fclose(file) != 0) done = false;
    return done ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeBlenderRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<PanoBlender*>(handle);
}

/**
 * Corrects one shot's lens before stitching. [params]: axisX, axisY, scale, five distortion
 * terms, projection, focal, red (3), blue (3), vignetting (3), vignetting scale; see LensUndistort.
 */
JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_PanoramaStitcher_nativeUndistort(
        JNIEnv* env, jobject, jobject bitmap, jdoubleArray params) {
    if (params == nullptr || env->GetArrayLength(params) < 20) {
        throwIo(env, "Bad lens parameters");
        return JNI_FALSE;
    }
    double v[20];
    env->GetDoubleArrayRegion(params, 0, 20, v);
    photograin::LensUndistort lens;
    lens.axisX = v[0];
    lens.axisY = v[1];
    lens.scale = v[2];
    for (int i = 0; i < 5; ++i) lens.distortion[i] = v[3 + i];
    lens.projection = static_cast<int>(v[8]);
    lens.focal = v[9];
    for (int i = 0; i < 3; ++i) {
        lens.red[i] = v[10 + i];
        lens.blue[i] = v[13 + i];
        lens.vignette[i] = v[16 + i];
    }
    lens.vignetteScale = v[19];
    lens.linear = env->GetArrayLength(params) > 20 && [&] {
        double flag = 0;
        env->GetDoubleArrayRegion(params, 20, 1, &flag);
        return flag != 0;
    }();
    PanoSource source;
    if (!lock(env, bitmap, &source)) return JNI_FALSE;
    // lock() hands out the bitmap's own, writable pixels; PanoSource only keeps them const for stitching.
    const bool ok = photograin::undistort(lens, const_cast<void*>(source.pixels), source.width, source.height, source.stride, source.half);
    AndroidBitmap_unlockPixels(env, bitmap);
    return ok ? JNI_TRUE : JNI_FALSE;
}

}  // extern "C"
