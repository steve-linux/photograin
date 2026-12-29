// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between RawDecoder and io.github.steve_linux.photograin.data.RawImage.
#include <android/bitmap.h>
#include <jni.h>

#include <string>
#include <vector>

#include "jni_memory.h"
#include "raw_decoder.h"

using photograin::RawDecoder;
using photograin::RawInfo;

namespace {

void throwIo(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message);
}

/** Opens [path] into [decoder]; throws and returns false on failure. */
bool open(JNIEnv* env, RawDecoder* decoder, jstring path) {
    const char* p = env->GetStringUTFChars(path, nullptr);
    if (p == nullptr) return false;
    int ret = 0;
    const bool fits = photograin::fitsInMemory([&] { ret = decoder->openFile(p); });
    env->ReleaseStringUTFChars(path, p);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return false;
    }
    if (ret != 0) {
        throwIo(env, RawDecoder::errorMessage(ret));
        return false;
    }
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jobjectArray JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeProbe(
        JNIEnv* env, jobject, jstring path, jfloatArray color) {
    RawDecoder decoder;
    if (!open(env, &decoder, path)) return nullptr;
    RawInfo info;
    int ret = 0;
    const bool fits = photograin::fitsInMemory([&] { ret = decoder.probe(&info); });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (ret != 0) {
        throwIo(env, RawDecoder::errorMessage(ret));
        return nullptr;
    }
    // Layout read by RawImage.probe: colors, as shot, daylight, rgb_cam, then six presets.
    if (color != nullptr && env->GetArrayLength(color) >= 34) {
        photograin::RawColorInfo c;
        decoder.colorInfo(&c);
        float out[34];
        out[0] = static_cast<float>(c.colors);
        for (int i = 0; i < 3; ++i) out[1 + i] = c.asShot[i];
        for (int i = 0; i < 3; ++i) out[4 + i] = c.daylight[i];
        for (int i = 0; i < 9; ++i) out[7 + i] = c.rgbCam[i];
        for (int p = 0; p < 6; ++p) {
            for (int i = 0; i < 3; ++i) out[16 + p * 3 + i] = c.presets[p][i];
        }
        env->SetFloatArrayRegion(color, 0, 34, out);
    }
    const std::string values[] = {
        std::to_string(info.width), std::to_string(info.height), std::to_string(info.flip),
        info.make, info.model, info.lens, std::to_string(info.focal), std::to_string(info.aperture),
        info.correctsLens ? "1" : "0",
    };
    auto cls = env->FindClass("java/lang/String");
    if (cls == nullptr) return nullptr;
    auto result = env->NewObjectArray(9, cls, nullptr);
    if (result == nullptr) return nullptr;
    for (int i = 0; i < 9; ++i) {
        auto value = env->NewStringUTF(values[i].c_str());
        if (value == nullptr) return nullptr;
        env->SetObjectArrayElement(result, i, value);
        env->DeleteLocalRef(value);
    }
    return result;
}

JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeDevelop(
        JNIEnv* env, jobject, jstring path, jboolean halfSize, jboolean autoBright, jint demosaic,
        jboolean reconstructHighlights, jboolean linear) {
    auto* decoder = new RawDecoder();
    if (!open(env, decoder, path)) {
        delete decoder;
        return 0;
    }
    photograin::DevelopOptions options;
    options.demosaic = demosaic == 0 ? photograin::Demosaic::AHD
                     : demosaic == 2 ? photograin::Demosaic::AMAZE : photograin::Demosaic::RCD;
    options.reconstructHighlights = reconstructHighlights == JNI_TRUE;
    options.linear = linear == JNI_TRUE;
    int ret = 0;
    const bool fits = photograin::fitsInMemory([&] {
        ret = decoder->develop(halfSize == JNI_TRUE, autoBright == JNI_TRUE, options);
    });
    if (!fits) {
        delete decoder;
        photograin::throwOutOfMemory(env);
        return 0;
    }
    if (ret != 0) {
        delete decoder;
        throwIo(env, RawDecoder::errorMessage(ret));
        return 0;
    }
    return reinterpret_cast<jlong>(decoder);
}

JNIEXPORT jint JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeWidth(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<RawDecoder*>(handle)->developedWidth();
}

JNIEXPORT jint JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeHeight(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<RawDecoder*>(handle)->developedHeight();
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeCopyTo(
        JNIEnv* env, jobject, jlong handle, jobject bitmap) {
    auto* decoder = reinterpret_cast<RawDecoder*>(handle);
    AndroidBitmapInfo info;
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_F16 ||
        static_cast<int>(info.width) != decoder->developedWidth() ||
        static_cast<int>(info.height) != decoder->developedHeight()) {
        throwIo(env, "Bitmap does not match the developed image");
        return;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "Cannot lock bitmap pixels");
        return;
    }
    const bool fits = photograin::fitsInMemory([&] {
        decoder->copyRgbaHalf(static_cast<uint16_t*>(pixels), info.stride);
    });
    AndroidBitmap_unlockPixels(env, bitmap);
    if (!fits) photograin::throwOutOfMemory(env);
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeRelease(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<RawDecoder*>(handle);
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_steve_1linux_photograin_data_RawImage_nativeThumbnail(JNIEnv* env, jobject, jstring path) {
    RawDecoder decoder;
    if (!open(env, &decoder, path)) return nullptr;
    std::vector<uint8_t> jpeg;
    int ret = 0;
    const bool fits = photograin::fitsInMemory([&] { ret = decoder.thumbnail(&jpeg); });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (ret != 0 || jpeg.empty()) return nullptr;
    jbyteArray result = env->NewByteArray(static_cast<jsize>(jpeg.size()));
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(jpeg.size()),
                                reinterpret_cast<const jbyte*>(jpeg.data()));
    }
    return result;
}

}  // extern "C"
