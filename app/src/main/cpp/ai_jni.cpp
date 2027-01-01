// SPDX-License-Identifier: GPL-3.0-or-later
// JNI glue between the AI models and io.github.steve_linux.photograin.data: upscaler for
// AiUpscaler, segmenter for SubjectSegmenter, inpainter for ObjectRemover, selector for
// ObjectSelector, denoiser for AiDenoiser, stylizer for AiStylizer.
#include <android/asset_manager_jni.h>
#include <android/bitmap.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <fstream>
#include <iterator>
#include <string>
#include <vector>

#include "denoiser.h"
#include "inpainter.h"
#include "jni_memory.h"
#include "mat.h"
#include "segmenter.h"
#include "selector.h"
#include "stylizer.h"
#include "upscaler.h"

using photograin::Denoiser;
using photograin::Inpainter;
using photograin::Segmenter;
using photograin::Selector;
using photograin::Stylizer;
using photograin::Upscaler;

namespace {

void throwIo(JNIEnv* env, const std::string& message) {
    jclass cls = env->FindClass("java/io/IOException");
    if (cls != nullptr) env->ThrowNew(cls, message.c_str());
}

bool readAsset(AAssetManager* assets, const char* name, std::vector<unsigned char>* out) {
    AAsset* asset = AAssetManager_open(assets, name, AASSET_MODE_BUFFER);
    if (asset == nullptr) return false;
    out->resize(AAsset_getLength(asset));
    bool ok = AAsset_read(asset, out->data(), out->size()) == static_cast<int>(out->size());
    AAsset_close(asset);
    return ok;
}

bool readAsset(JNIEnv* env, AAssetManager* assets, jstring name, std::vector<unsigned char>* out) {
    const char* chars = env->GetStringUTFChars(name, nullptr);
    bool ok = readAsset(assets, chars, out);
    env->ReleaseStringUTFChars(name, chars);
    return ok;
}

/** Locks an RGBA_8888 [bitmap]; throws and returns null on failure. */
/** The Java string [s] as UTF-8. */
std::string utf8(JNIEnv* env, jstring s) {
    const char* chars = env->GetStringUTFChars(s, nullptr);
    std::string out(chars);
    env->ReleaseStringUTFChars(s, chars);
    return out;
}

/** The whole file at [path]; false if it cannot be read. */
bool readFile(const std::string& path, std::vector<unsigned char>* out) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out->assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
    return !in.bad();
}

uint8_t* lock(JNIEnv* env, jobject bitmap, AndroidBitmapInfo* info) {
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info->format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        throwIo(env, "Expected an ARGB_8888 bitmap");
        return nullptr;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "Cannot lock bitmap pixels");
        return nullptr;
    }
    return static_cast<uint8_t*>(pixels);
}

/** Reads the [param] and [model] assets; throws and returns false on failure. */
bool readModel(JNIEnv* env, jobject assetManager, jstring param, jstring model,
               std::vector<unsigned char>* paramData, std::vector<unsigned char>* modelData) {
    AAssetManager* assets = AAssetManager_fromJava(env, assetManager);
    bool read = readAsset(env, assets, param, paramData) && readAsset(env, assets, model, modelData);
    if (!read) throwIo(env, "Cannot read the model from the app");
    return read;
}

/** Locks an RGBA_8888 or RGBA_F16 [bitmap]; throws and returns null on failure. */
uint8_t* lockAny(JNIEnv* env, jobject bitmap, AndroidBitmapInfo* info) {
    void* pixels = nullptr;
    if (AndroidBitmap_getInfo(env, bitmap, info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        (info->format != ANDROID_BITMAP_FORMAT_RGBA_8888 && info->format != ANDROID_BITMAP_FORMAT_RGBA_F16)) {
        throwIo(env, "Expected an ARGB_8888 or RGBA_F16 bitmap");
        return nullptr;
    }
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
        throwIo(env, "Cannot lock bitmap pixels");
        return nullptr;
    }
    return static_cast<uint8_t*>(pixels);
}

/** The RGB of a locked bitmap as interleaved floats, 0..1 for 8 bits, as stored for half floats. */
std::vector<float> toFloats(const uint8_t* pixels, const AndroidBitmapInfo& info) {
    const int w = static_cast<int>(info.width), h = static_cast<int>(info.height);
    std::vector<float> out(static_cast<size_t>(w) * h * 3);
    for (int y = 0; y < h; y++) {
        const uint8_t* row = pixels + static_cast<size_t>(y) * info.stride;
        float* dst = out.data() + static_cast<size_t>(y) * w * 3;
        if (info.format == ANDROID_BITMAP_FORMAT_RGBA_F16) {
            const auto* half = reinterpret_cast<const unsigned short*>(row);
            for (int x = 0; x < w; x++) {
                for (int c = 0; c < 3; c++) dst[x * 3 + c] = ncnn::float16_to_float32(half[x * 4 + c]);
            }
        } else {
            for (int x = 0; x < w; x++) {
                for (int c = 0; c < 3; c++) dst[x * 3 + c] = row[x * 4 + c] / 255.f;
            }
        }
    }
    return out;
}

/** Writes interleaved RGB floats into a locked bitmap of the same size, keeping its alpha. */
void fromFloats(const float* rgb, uint8_t* pixels, const AndroidBitmapInfo& info) {
    const int w = static_cast<int>(info.width), h = static_cast<int>(info.height);
    for (int y = 0; y < h; y++) {
        uint8_t* row = pixels + static_cast<size_t>(y) * info.stride;
        const float* src = rgb + static_cast<size_t>(y) * w * 3;
        if (info.format == ANDROID_BITMAP_FORMAT_RGBA_F16) {
            auto* half = reinterpret_cast<unsigned short*>(row);
            for (int x = 0; x < w; x++) {
                for (int c = 0; c < 3; c++) half[x * 4 + c] = ncnn::float32_to_float16(src[x * 3 + c]);
            }
        } else {
            for (int x = 0; x < w; x++) {
                for (int c = 0; c < 3; c++) {
                    row[x * 4 + c] = static_cast<uint8_t>(std::lround(std::clamp(src[x * 3 + c], 0.f, 1.f) * 255.f));
                }
            }
        }
    }
}

/** Whether two locked bitmaps have the same size and format. */
/** Set to stop the enlargement under way: one flag for the whole library, as only one runs at a time. */
std::atomic<bool> gUpscaleCancel{false};

bool sameShape(const AndroidBitmapInfo& a, const AndroidBitmapInfo& b) {
    return a.width == b.width && a.height == b.height && a.format == b.format;
}

}  // namespace

extern "C" {

/**
 * Loads [param] and [model] from the app's assets, mixed with [weakModel] when [denoise] is below 1
 * (see Upscaler::load); returns a handle, or 0 after throwing.
 */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_AiUpscaler_nativeLoad(
        JNIEnv* env, jobject, jobject assetManager, jstring param, jstring model, jstring weakModel, jfloat denoise,
        jboolean gpu) {
    std::vector<unsigned char> paramData, modelData, weakData;
    if (!readModel(env, assetManager, param, model, &paramData, &modelData)) return 0;
    if (denoise < 1.f && !readAsset(env, AAssetManager_fromJava(env, assetManager), weakModel, &weakData)) {
        throwIo(env, "Cannot read the model from the app");
        return 0;
    }
    auto* upscaler = new Upscaler();
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = upscaler->load(
            std::string(paramData.begin(), paramData.end()), std::move(modelData), weakData, denoise, gpu,
            &error);
    });
    if (!ok) {
        delete upscaler;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(upscaler);
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_AiUpscaler_nativeUsesGpu(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<Upscaler*>(handle)->gpu();
}

/** Makes a running or later nativeRun stop with an error, until nativeSetCancel(false). */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiUpscaler_nativeSetCancel(JNIEnv*, jobject, jboolean cancel) {
    gUpscaleCancel = cancel;
}

/** Frees an upscaling model loaded by nativeLoad. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiUpscaler_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Upscaler*>(handle);
}

/** Enlarges [input] four times into [output], which must be exactly four times its size. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiUpscaler_nativeRun(
        JNIEnv* env, jobject, jlong handle, jobject input, jobject output, jboolean alpha) {
    AndroidBitmapInfo inInfo, outInfo;
    uint8_t* in = lock(env, input, &inInfo);
    if (in == nullptr) return;
    uint8_t* out = lock(env, output, &outInfo);
    if (out == nullptr) {
        AndroidBitmap_unlockPixels(env, input);
        return;
    }
    std::string error;
    bool ok = outInfo.width == inInfo.width * Upscaler::kScale && outInfo.height == inInfo.height * Upscaler::kScale;
    const bool fits = photograin::fitsInMemory([&] {
        if (!ok) {
            error = "Output bitmap has the wrong size";
            return;
        }
        ok = reinterpret_cast<Upscaler*>(handle)->run(in, static_cast<int>(inInfo.width), static_cast<int>(inInfo.height),
                                                      static_cast<int>(inInfo.stride), out, static_cast<int>(outInfo.stride),
                                                      alpha, &gUpscaleCancel, &error);
    });
    AndroidBitmap_unlockPixels(env, output);
    AndroidBitmap_unlockPixels(env, input);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    if (!ok) throwIo(env, error);
}

/** Loads the segmentation model from the app's assets; returns a handle, or 0 after throwing. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_SubjectSegmenter_nativeLoad(
        JNIEnv* env, jobject, jobject assetManager, jstring param, jstring model) {
    std::vector<unsigned char> paramData, modelData;
    if (!readModel(env, assetManager, param, model, &paramData, &modelData)) return 0;
    auto* segmenter = new Segmenter();
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = segmenter->load(
            std::string(paramData.begin(), paramData.end()), std::move(modelData), &error);
    });
    if (!ok) {
        delete segmenter;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(segmenter);
}

/**
 * Loads a segmentation model from the files [param] and [model] (a model pack), for a [size]
 * square input normalized with [mean] and [deviation], its output stretched to 0..1 if
 * [normalizeOutput]; returns a handle, or 0 after throwing.
 */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_SubjectSegmenter_nativeLoadFile(
        JNIEnv* env, jobject, jstring param, jstring model, jint size, jfloatArray mean, jfloatArray deviation,
        jboolean normalizeOutput) {
    if (env->GetArrayLength(mean) != 3 || env->GetArrayLength(deviation) != 3) {
        throwIo(env, "Expected three values for each channel");
        return 0;
    }
    float m[3], d[3];
    env->GetFloatArrayRegion(mean, 0, 3, m);
    env->GetFloatArrayRegion(deviation, 0, 3, d);
    auto* segmenter = new Segmenter(size, m, d, normalizeOutput);
    const char* paramPath = env->GetStringUTFChars(param, nullptr);
    const char* modelPath = env->GetStringUTFChars(model, nullptr);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] { ok = segmenter->loadFiles(paramPath, modelPath, &error); });
    env->ReleaseStringUTFChars(param, paramPath);
    env->ReleaseStringUTFChars(model, modelPath);
    if (!ok) {
        delete segmenter;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(segmenter);
}

/** Frees a segmentation model loaded by nativeLoad or nativeLoadFile. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_SubjectSegmenter_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Segmenter*>(handle);
}

/** The subject of [input] as size() squared bytes, or null after throwing. */
JNIEXPORT jbyteArray JNICALL
Java_io_github_steve_1linux_photograin_data_SubjectSegmenter_nativeRun(
        JNIEnv* env, jobject, jlong handle, jobject input) {
    AndroidBitmapInfo info;
    uint8_t* in = lock(env, input, &info);
    if (in == nullptr) return nullptr;
    auto* segmenter = reinterpret_cast<Segmenter*>(handle);
    std::vector<uint8_t> mask;
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        mask.resize(static_cast<size_t>(segmenter->size()) * segmenter->size());
        ok = segmenter->run(in, static_cast<int>(info.width), static_cast<int>(info.height),
                            static_cast<int>(info.stride), mask.data(), &error);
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
    jbyteArray out = env->NewByteArray(static_cast<jsize>(mask.size()));
    if (out != nullptr) {
        env->SetByteArrayRegion(out, 0, static_cast<jsize>(mask.size()), reinterpret_cast<const jbyte*>(mask.data()));
    }
    return out;
}

/** Sky U^2-Net-p uses a fixed 384 square and absolute, calibrated sigmoid probabilities. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_SkySelector_nativeLoad(
        JNIEnv* env, jobject, jobject assetManager, jstring param, jstring model) {
    std::vector<unsigned char> paramData, modelData;
    if (!readModel(env, assetManager, param, model, &paramData, &modelData)) return 0;
    auto* segmenter = new Segmenter(384, nullptr, nullptr, false);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = segmenter->load(
            std::string(paramData.begin(), paramData.end()), std::move(modelData), &error);
    });
    if (!ok) {
        delete segmenter;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(segmenter);
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_steve_1linux_photograin_data_SkySelector_nativeRun(
        JNIEnv* env, jobject instance, jlong handle, jobject input) {
    return Java_io_github_steve_1linux_photograin_data_SubjectSegmenter_nativeRun(env, instance, handle, input);
}

/** Frees the sky model loaded by nativeLoad. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_SkySelector_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Segmenter*>(handle);
}

/** Loads the inpainting model from the app's assets; returns a handle, or 0 after throwing. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectRemover_nativeLoad(
        JNIEnv* env, jobject, jobject assetManager, jstring param, jstring model) {
    std::vector<unsigned char> paramData, modelData;
    if (!readModel(env, assetManager, param, model, &paramData, &modelData)) return 0;
    auto* inpainter = new Inpainter();
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = inpainter->load(
            std::string(paramData.begin(), paramData.end()), std::move(modelData), &error);
    });
    if (!ok) {
        delete inpainter;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(inpainter);
}

/** Frees the inpainting model loaded by nativeLoad. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectRemover_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Inpainter*>(handle);
}

/**
 * Fills the holes of [image], an Inpainter::kSize square, in place; [mask] has one byte per
 * pixel, nonzero in the holes.
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectRemover_nativeRun(
        JNIEnv* env, jobject, jlong handle, jobject image, jbyteArray mask) {
    constexpr int n = Inpainter::kSize;
    if (env->GetArrayLength(mask) != n * n) {
        throwIo(env, "The mask has the wrong size");
        return;
    }
    AndroidBitmapInfo info;
    uint8_t* pixels = lock(env, image, &info);
    if (pixels == nullptr) return;
    std::string error;
    bool ok = static_cast<int>(info.width) == n && static_cast<int>(info.height) == n;
    const bool fits = photograin::fitsInMemory([&] {
        if (!ok) {
            error = "The image has the wrong size";
            return;
        }
        std::vector<uint8_t> in(n * n * 4), out(n * n * 4), holes(n * n);
        for (int y = 0; y < n; y++) std::copy_n(pixels + y * info.stride, n * 4, in.data() + y * n * 4);
        env->GetByteArrayRegion(mask, 0, n * n, reinterpret_cast<jbyte*>(holes.data()));
        ok = reinterpret_cast<Inpainter*>(handle)->run(in.data(), holes.data(), out.data(), &error);
        if (ok) for (int y = 0; y < n; y++) std::copy_n(out.data() + y * n * 4, n * 4, pixels + y * info.stride);
    });
    AndroidBitmap_unlockPixels(env, image);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    if (!ok) throwIo(env, error);
}

/** Loads the selection model from the app's assets; returns a handle, or 0 after throwing. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectSelector_nativeLoad(
        JNIEnv* env, jobject, jobject assetManager, jstring encoderParam, jstring encoderModel,
        jstring decoderParam, jstring decoderModel, jstring prompt) {
    std::vector<unsigned char> encParam, encModel, decParam, decModel, promptData;
    if (!readModel(env, assetManager, encoderParam, encoderModel, &encParam, &encModel) ||
        !readModel(env, assetManager, decoderParam, decoderModel, &decParam, &decModel)) {
        return 0;
    }
    if (!readAsset(env, AAssetManager_fromJava(env, assetManager), prompt, &promptData)) {
        throwIo(env, "Cannot read the model from the app");
        return 0;
    }
    auto* selector = new Selector();
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = selector->load(
            std::string(encParam.begin(), encParam.end()), std::move(encModel),
            std::string(decParam.begin(), decParam.end()), std::move(decModel), promptData, &error);
    });
    if (!ok) {
        delete selector;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(selector);
}

/**
 * Loads SAM 2.1 from the files of a model pack: encoder, decoder and prompt weights. Returns a
 * handle, or 0 after throwing.
 */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectSelector_nativeLoadSam2(
        JNIEnv* env, jobject, jstring encoderParam, jstring encoderModel,
        jstring decoderParam, jstring decoderModel, jstring prompt) {
    std::vector<unsigned char> promptData;
    if (!readFile(utf8(env, prompt), &promptData)) {
        throwIo(env, "Cannot read the model pack");
        return 0;
    }
    auto* selector = new Selector();
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = selector->loadSam2(
            utf8(env, encoderParam), utf8(env, encoderModel), utf8(env, decoderParam),
            utf8(env, decoderModel), promptData, &error);
    });
    if (!ok) {
        delete selector;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(selector);
}

/** Frees the object selection models loaded by nativeLoad or nativeLoadSam2. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectSelector_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Selector*>(handle);
}

/** Reads [image], upright with a long edge of at most Selector::kSize, for later selections. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectSelector_nativeEncode(
        JNIEnv* env, jobject, jlong handle, jobject image) {
    AndroidBitmapInfo info;
    uint8_t* pixels = lock(env, image, &info);
    if (pixels == nullptr) return;
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = reinterpret_cast<Selector*>(handle)->encode(pixels, static_cast<int>(info.width), static_cast<int>(info.height),
                                                         static_cast<int>(info.stride), &error);
    });
    AndroidBitmap_unlockPixels(env, image);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    if (!ok) throwIo(env, error);
}

/**
 * The object at the taps of the last encoded image: [coords] holds x, y pairs in its pixels
 * and [labels] 1 to include or 0 to leave out each one. Returns Selector::kMaskSize squared
 * values, positive on the object, or null after throwing.
 */
JNIEXPORT jfloatArray JNICALL
Java_io_github_steve_1linux_photograin_data_ObjectSelector_nativeSelect(
        JNIEnv* env, jobject, jlong handle, jfloatArray coords, jintArray labels) {
    const int n = env->GetArrayLength(labels);
    if (env->GetArrayLength(coords) != 2 * n) {
        throwIo(env, "Expected two coordinates per tap");
        return nullptr;
    }
    std::vector<float> xy(2 * n);
    std::vector<int> kinds(n);
    env->GetFloatArrayRegion(coords, 0, 2 * n, xy.data());
    env->GetIntArrayRegion(labels, 0, n, reinterpret_cast<jint*>(kinds.data()));
    std::vector<float> mask(Selector::kMaskSize * Selector::kMaskSize);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = reinterpret_cast<Selector*>(handle)->select(xy.data(), kinds.data(), n, mask.data(), &error);
    });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (!ok) {
        throwIo(env, error);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(mask.size()));
    if (out != nullptr) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(mask.size()), mask.data());
    return out;
}

/** Loads SCUNet from the files of its model pack; returns a handle, or 0 after throwing. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_AiDenoiser_nativeLoadFile(
        JNIEnv* env, jobject, jstring param, jstring model, jboolean gpu) {
    auto* denoiser = new Denoiser();
    const char* paramPath = env->GetStringUTFChars(param, nullptr);
    const char* modelPath = env->GetStringUTFChars(model, nullptr);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] { ok = denoiser->loadFiles(paramPath, modelPath, gpu, &error); });
    env->ReleaseStringUTFChars(param, paramPath);
    env->ReleaseStringUTFChars(model, modelPath);
    if (!ok) {
        delete denoiser;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(denoiser);
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_AiDenoiser_nativeUsesGpu(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<Denoiser*>(handle)->gpu();
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiDenoiser_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Denoiser*>(handle);
}

/**
 * Removes the noise of [input] into [output], a bitmap of the same size and format (ARGB_8888
 * or RGBA_F16). [progress]'s step(done, total) is called after each tile; when it returns false
 * the work stops and this returns false. Throws on failure.
 */
JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_AiDenoiser_nativeRun(
        JNIEnv* env, jobject, jlong handle, jobject input, jobject output, jobject progress) {
    jclass progressClass = env->GetObjectClass(progress);
    jmethodID step = env->GetMethodID(progressClass, "step", "(II)Z");
    if (step == nullptr) return JNI_FALSE;
    AndroidBitmapInfo inInfo, outInfo;
    uint8_t* in = lockAny(env, input, &inInfo);
    if (in == nullptr) return JNI_FALSE;
    std::vector<float> rgb;
    bool fits = photograin::fitsInMemory([&] { rgb = toFloats(in, inInfo); });
    AndroidBitmap_unlockPixels(env, input);

    std::string error;
    bool ok = false;
    // No bitmap stays locked while the model runs: the callback goes back into Kotlin.
    fits = fits && photograin::fitsInMemory([&] {
        ok = reinterpret_cast<Denoiser*>(handle)->run(
                rgb.data(), static_cast<int>(inInfo.width), static_cast<int>(inInfo.height), rgb.data(),
                [&](int done, int total) {
                    if (env->ExceptionCheck()) return false;
                    return env->CallBooleanMethod(progress, step, done, total) == JNI_TRUE && !env->ExceptionCheck();
                },
                &error);
    });
    if (env->ExceptionCheck()) return JNI_FALSE;
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return JNI_FALSE;
    }
    if (!ok) {
        if (!error.empty()) throwIo(env, error);
        return JNI_FALSE;
    }
    uint8_t* out = lockAny(env, output, &outInfo);
    if (out == nullptr) return JNI_FALSE;
    if (!sameShape(inInfo, outInfo)) {
        AndroidBitmap_unlockPixels(env, output);
        throwIo(env, "Output bitmap does not match the input");
        return JNI_FALSE;
    }
    fromFloats(rgb.data(), out, outInfo);
    AndroidBitmap_unlockPixels(env, output);
    return JNI_TRUE;
}

/**
 * Writes [original] + ([denoised] - [original]) * [amount] into [output]; all three have the same
 * size and format (ARGB_8888 or RGBA_F16), and [output] may be either of the others.
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiDenoiser_nativeBlend(
        JNIEnv* env, jobject, jobject original, jobject denoised, jobject output, jfloat amount) {
    AndroidBitmapInfo aInfo, bInfo, oInfo;
    uint8_t* a = lockAny(env, original, &aInfo);
    if (a == nullptr) return;
    std::vector<float> from, to;
    bool fits = photograin::fitsInMemory([&] { from = toFloats(a, aInfo); });
    AndroidBitmap_unlockPixels(env, original);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    uint8_t* b = lockAny(env, denoised, &bInfo);
    if (b == nullptr) return;
    fits = photograin::fitsInMemory([&] { to = toFloats(b, bInfo); });
    AndroidBitmap_unlockPixels(env, denoised);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    if (!sameShape(aInfo, bInfo)) {
        throwIo(env, "The bitmaps to blend do not match");
        return;
    }
    for (size_t i = 0; i < from.size(); i++) from[i] += (to[i] - from[i]) * amount;
    uint8_t* o = lockAny(env, output, &oInfo);
    if (o == nullptr) return;
    if (sameShape(aInfo, oInfo)) {
        fromFloats(from.data(), o, oInfo);
    } else {
        throwIo(env, "Output bitmap does not match the input");
    }
    AndroidBitmap_unlockPixels(env, output);
}

/** Loads a style of the styles pack ([kind] as Stylizer::Kind); returns a handle, or 0 after throwing. */
JNIEXPORT jlong JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeLoad(
        JNIEnv* env, jobject, jstring param, jstring model, jint kind, jboolean gpu) {
    auto* stylizer = new Stylizer();
    const std::string paramPath = utf8(env, param);
    const std::string modelPath = utf8(env, model);
    std::string error;
    bool ok = false;
    const bool fits = photograin::fitsInMemory([&] {
        ok = stylizer->loadFiles(paramPath, modelPath, static_cast<Stylizer::Kind>(kind), gpu, &error);
    });
    if (!ok) {
        delete stylizer;
        if (fits) throwIo(env, error); else photograin::throwOutOfMemory(env);
        return 0;
    }
    return reinterpret_cast<jlong>(stylizer);
}

/**
 * The style code (Stylizer::styleCode) of [style], a Stylizer::kCodeImage square bitmap, with the
 * style code model [handle]; null after throwing.
 */
JNIEXPORT jfloatArray JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeStyleCode(JNIEnv* env, jobject, jlong handle, jobject style) {
    AndroidBitmapInfo info;
    uint8_t* pixels = lockAny(env, style, &info);
    if (pixels == nullptr) return nullptr;
    std::vector<float> rgb;
    bool fits = photograin::fitsInMemory([&] { rgb = toFloats(pixels, info); });
    AndroidBitmap_unlockPixels(env, style);
    if (info.width != Stylizer::kCodeImage || info.height != Stylizer::kCodeImage) {
        throwIo(env, "The style image has the wrong size");
        return nullptr;
    }
    std::vector<float> code(Stylizer::kCodeSize);
    std::string error;
    bool ok = false;
    fits = fits && photograin::fitsInMemory([&] { ok = reinterpret_cast<Stylizer*>(handle)->styleCode(rgb.data(), code.data(), &error); });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    if (!ok) {
        throwIo(env, error);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(Stylizer::kCodeSize);
    if (out != nullptr) env->SetFloatArrayRegion(out, 0, Stylizer::kCodeSize, code.data());
    return out;
}

/** Gives the style transfer model [handle] the style [code] (Stylizer::kCodeSize floats) of its next runs. */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeSetStyleCode(JNIEnv* env, jobject, jlong handle, jfloatArray code) {
    if (env->GetArrayLength(code) != Stylizer::kCodeSize) {
        throwIo(env, "The style code has the wrong size");
        return;
    }
    jfloat* values = env->GetFloatArrayElements(code, nullptr);
    reinterpret_cast<Stylizer*>(handle)->setStyleCode(values);
    env->ReleaseFloatArrayElements(code, values, JNI_ABORT);
}

JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeUsesGpu(JNIEnv*, jobject, jlong handle) {
    return reinterpret_cast<Stylizer*>(handle)->gpu();
}

JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeFree(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Stylizer*>(handle);
}

/**
 * [input] in the style into [output], a bitmap of the same size and format (ARGB_8888 or
 * RGBA_F16). [progress]'s step(done, total) is called after each run of the model; when it
 * returns false the work stops and this returns false. Throws on failure.
 */
JNIEXPORT jboolean JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeRun(
        JNIEnv* env, jobject, jlong handle, jobject input, jobject output, jobject progress) {
    jclass progressClass = env->GetObjectClass(progress);
    jmethodID step = env->GetMethodID(progressClass, "step", "(II)Z");
    if (step == nullptr) return JNI_FALSE;
    AndroidBitmapInfo inInfo, outInfo;
    uint8_t* in = lockAny(env, input, &inInfo);
    if (in == nullptr) return JNI_FALSE;
    std::vector<float> rgb;
    bool fits = photograin::fitsInMemory([&] { rgb = toFloats(in, inInfo); });
    AndroidBitmap_unlockPixels(env, input);
    std::string error;
    bool ok = false;
    // No bitmap stays locked while the model runs: the callback goes back into Kotlin.
    fits = fits && photograin::fitsInMemory([&] {
        ok = reinterpret_cast<Stylizer*>(handle)->run(
                rgb.data(), static_cast<int>(inInfo.width), static_cast<int>(inInfo.height), rgb.data(),
                [&](int done, int total) {
                    if (env->ExceptionCheck()) return false;
                    return env->CallBooleanMethod(progress, step, done, total) == JNI_TRUE && !env->ExceptionCheck();
                },
                &error);
    });
    if (env->ExceptionCheck()) return JNI_FALSE;
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return JNI_FALSE;
    }
    if (!ok) {
        if (!error.empty()) throwIo(env, error);
        return JNI_FALSE;
    }
    uint8_t* out = lockAny(env, output, &outInfo);
    if (out == nullptr) return JNI_FALSE;
    if (!sameShape(inInfo, outInfo)) {
        AndroidBitmap_unlockPixels(env, output);
        throwIo(env, "Output bitmap does not match the input");
        return JNI_FALSE;
    }
    fromFloats(rgb.data(), out, outInfo);
    AndroidBitmap_unlockPixels(env, output);
    return JNI_TRUE;
}

/**
 * One of the filters without a model of [input] into [output], of the same size and format:
 * [filter] 0 comic, 1 pop art, 2 pixel art, 3 watercolour, 4 oil painting (ArtStyle.filter),
 * with its two sliders [a] and [b].
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeFilter(
        JNIEnv* env, jobject, jobject input, jobject output, jint filter, jfloat a, jfloat b) {
    AndroidBitmapInfo inInfo, outInfo;
    uint8_t* in = lockAny(env, input, &inInfo);
    if (in == nullptr) return;
    std::vector<float> rgb;
    bool fits = photograin::fitsInMemory([&] { rgb = toFloats(in, inInfo); });
    AndroidBitmap_unlockPixels(env, input);
    fits = fits && photograin::fitsInMemory([&] {
        const int w = static_cast<int>(inInfo.width), h = static_cast<int>(inInfo.height);
        std::vector<float> styled(rgb.size());
        switch (filter) {
            case 1: photograin::popArtFilter(rgb.data(), w, h, styled.data(), a, b); break;
            case 2: photograin::pixelArtFilter(rgb.data(), w, h, styled.data(), a, b); break;
            case 3: photograin::watercolorFilter(rgb.data(), w, h, styled.data(), a, b); break;
            case 4: photograin::oilPaintFilter(rgb.data(), w, h, styled.data(), a, b); break;
            default: photograin::comicFilter(rgb.data(), w, h, styled.data(), a, b); break;
        }
        rgb.swap(styled);
    });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    uint8_t* out = lockAny(env, output, &outInfo);
    if (out == nullptr) return;
    if (sameShape(inInfo, outInfo)) {
        fromFloats(rgb.data(), out, outInfo);
    } else {
        throwIo(env, "Output bitmap does not match the input");
    }
    AndroidBitmap_unlockPixels(env, output);
}

/**
 * Copies the values of [input] (ARGB_8888 or RGBA_F16) as they are stored into [output], of the
 * same size and any of the two formats: no colour conversion, unlike drawing one into the other.
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeCopy(JNIEnv* env, jobject, jobject input, jobject output) {
    AndroidBitmapInfo inInfo, outInfo;
    uint8_t* in = lockAny(env, input, &inInfo);
    if (in == nullptr) return;
    std::vector<float> rgb;
    const bool fits = photograin::fitsInMemory([&] { rgb = toFloats(in, inInfo); });
    AndroidBitmap_unlockPixels(env, input);
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return;
    }
    uint8_t* out = lockAny(env, output, &outInfo);
    if (out == nullptr) return;
    if (inInfo.width == outInfo.width && inInfo.height == outInfo.height) {
        fromFloats(rgb.data(), out, outInfo);
    } else {
        throwIo(env, "Output bitmap does not match the input");
    }
    AndroidBitmap_unlockPixels(env, output);
}

/**
 * [head] (the stylized face, back in the photo's place) over [styled] where [mask] (an ALPHA_8
 * bitmap) says, in place: styled = mask * head + (1 - mask) * styled, as DCT-Net's pipeline
 * blends its heads. All three have the same size; [styled] and [head] the same format.
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeBlendHead(
        JNIEnv* env, jobject, jobject styled, jobject head, jobject mask) {
    AndroidBitmapInfo sInfo, hInfo, mInfo;
    if (AndroidBitmap_getInfo(env, mask, &mInfo) != ANDROID_BITMAP_RESULT_SUCCESS ||
        mInfo.format != ANDROID_BITMAP_FORMAT_A_8) {
        throwIo(env, "Expected an ALPHA_8 mask");
        return;
    }
    uint8_t* h = lockAny(env, head, &hInfo);
    if (h == nullptr) return;
    std::vector<float> top;
    bool fits = photograin::fitsInMemory([&] { top = toFloats(h, hInfo); });
    AndroidBitmap_unlockPixels(env, head);
    uint8_t* s = fits ? lockAny(env, styled, &sInfo) : nullptr;
    if (!fits) photograin::throwOutOfMemory(env);
    if (s == nullptr) return;
    std::vector<float> bottom;
    fits = photograin::fitsInMemory([&] { bottom = toFloats(s, sInfo); });
    void* m = nullptr;
    if (!fits) {
        photograin::throwOutOfMemory(env);
    } else if (!sameShape(sInfo, hInfo) || mInfo.width != sInfo.width || mInfo.height != sInfo.height) {
        throwIo(env, "The bitmaps to blend do not match");
    } else if (AndroidBitmap_lockPixels(env, mask, &m) != ANDROID_BITMAP_RESULT_SUCCESS || m == nullptr) {
        throwIo(env, "Cannot read the mask");
    } else {
        const auto* alpha = static_cast<const uint8_t*>(m);
        const int w = static_cast<int>(sInfo.width);
        for (int y = 0; y < static_cast<int>(sInfo.height); y++) {
            for (int x = 0; x < w; x++) {
                const float a = alpha[static_cast<size_t>(y) * mInfo.stride + x] / 255.f;
                const size_t i = (static_cast<size_t>(y) * w + x) * 3;
                for (int c = 0; c < 3; c++) bottom[i + c] += (top[i + c] - bottom[i + c]) * a;
            }
        }
        AndroidBitmap_unlockPixels(env, mask);
        fromFloats(bottom.data(), s, sInfo);
    }
    AndroidBitmap_unlockPixels(env, styled);
}

/**
 * The guided maps (photograin::styleMaps) that take [guide] to [styled], both of the same size:
 * 6 floats a pixel; with [direct], maps that give [styled] itself (photograin::directMaps). Null
 * after throwing.
 */
JNIEXPORT jfloatArray JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeMaps(
        JNIEnv* env, jobject, jobject guide, jobject styled, jint radius, jfloat eps, jboolean direct) {
    AndroidBitmapInfo gInfo, sInfo;
    uint8_t* g = lockAny(env, guide, &gInfo);
    if (g == nullptr) return nullptr;
    std::vector<float> from, to, maps;
    bool fits = photograin::fitsInMemory([&] { from = toFloats(g, gInfo); });
    AndroidBitmap_unlockPixels(env, guide);
    uint8_t* s = fits ? lockAny(env, styled, &sInfo) : nullptr;
    if (!fits) photograin::throwOutOfMemory(env);
    if (s == nullptr) return nullptr;
    fits = photograin::fitsInMemory([&] { to = toFloats(s, sInfo); });
    AndroidBitmap_unlockPixels(env, styled);
    if (gInfo.width != sInfo.width || gInfo.height != sInfo.height) {
        throwIo(env, "The bitmaps do not match");
        return nullptr;
    }
    const int w = static_cast<int>(gInfo.width), h = static_cast<int>(gInfo.height);
    fits = fits && photograin::fitsInMemory([&] {
        maps.resize(static_cast<size_t>(w) * h * 6);
        if (direct) {
            photograin::directMaps(to.data(), w, h, maps.data());
        } else {
            photograin::styleMaps(from.data(), to.data(), w, h, radius, eps, maps.data());
        }
    });
    if (!fits) {
        photograin::throwOutOfMemory(env);
        return nullptr;
    }
    jfloatArray out = env->NewFloatArray(static_cast<jsize>(maps.size()));
    if (out != nullptr) env->SetFloatArrayRegion(out, 0, static_cast<jsize>(maps.size()), maps.data());
    return out;
}

/**
 * Applies [maps] ([mw] x [mh], from nativeMaps) to [bitmap] (ARGB_8888 or RGBA_F16, mutable), in
 * place, as photograin::applyStyleMaps does with the same [x0], [y0], [sx], [sy], [amount] and
 * [nearest].
 */
JNIEXPORT void JNICALL
Java_io_github_steve_1linux_photograin_data_AiStylizer_nativeApply(
        JNIEnv* env, jobject, jfloatArray maps, jint mw, jint mh, jobject bitmap, jdouble x0, jdouble y0, jdouble sx,
        jdouble sy, jfloat amount, jboolean nearest) {
    if (env->GetArrayLength(maps) != static_cast<jsize>(mw) * mh * 6) {
        throwIo(env, "The maps do not match their size");
        return;
    }
    AndroidBitmapInfo info;
    uint8_t* pixels = lockAny(env, bitmap, &info);
    if (pixels == nullptr) return;
    std::vector<float> rgb;
    const bool fits = photograin::fitsInMemory([&] { rgb = toFloats(pixels, info); });
    if (fits) {
        jfloat* m = env->GetFloatArrayElements(maps, nullptr);
        photograin::applyStyleMaps(m, mw, mh, rgb.data(), static_cast<int>(info.width), static_cast<int>(info.height),
                                   x0, y0, sx, sy, amount, nearest == JNI_TRUE);
        env->ReleaseFloatArrayElements(maps, m, JNI_ABORT);
        fromFloats(rgb.data(), pixels, info);
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    if (!fits) photograin::throwOutOfMemory(env);
}

}  // extern "C"
