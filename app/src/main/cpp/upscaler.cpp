// SPDX-License-Identifier: GPL-3.0-or-later
#include "upscaler.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <sstream>

#include "net.h"
#include "ncnn_cpu.h"
#include "run_memory.h"
#if NCNN_VULKAN
#include "gpu.h"
#endif

namespace photograin {

namespace {
constexpr int kTile = 400;  // input pixels per tile side, before padding
// Context around each tile, cut away from the result. The 33 convolutions see 33 pixels each way;
// with 10, as realesrgan-ncnn-vulkan uses, tile edges came out up to 50 levels off (visible lines),
// with 24 at most 2, with 32 at most 1, for about 15% more work.
constexpr int kPad = 32;
constexpr uint32_t kFp16Tag = 0x01306B47;  // ncnn's marker before fp16 weights

/** Multiplies every value of [m] by [factor]. Done by hand: ncnn's helper needs its Scale layer. */
void scale(ncnn::Mat& m, float factor) {
    for (int c = 0; c < m.c; c++) {
        float* p = m.channel(c);
        const int n = m.w * m.h;
        for (int i = 0; i < n; i++) p[i] *= factor;
    }
}
/** The value of [key] in the "key=value" fields of a param line, or [fallback]. */
int field(const std::vector<std::string>& tokens, const std::string& key, int fallback) {
    for (const auto& t : tokens) {
        if (t.size() > key.size() && t.compare(0, key.size(), key) == 0 && t[key.size()] == '=') {
            return std::atoi(t.c_str() + key.size() + 1);
        }
    }
    return fallback;
}
/** [values] (w x h, 3 floats a pixel) blurred in place by a Gaussian of [sigma] pixels, edges repeated. */
void gaussianBlur(std::vector<float>& values, int w, int h, float sigma) {
    const int radius = static_cast<int>(std::ceil(sigma * 3));
    std::vector<float> kernel(2 * radius + 1);
    float sum = 0;
    for (int i = -radius; i <= radius; i++) sum += kernel[i + radius] = std::exp(-0.5f * i * i / (sigma * sigma));
    for (float& k : kernel) k /= sum;
    std::vector<float> tmp(values.size());
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            float acc[3] = {0, 0, 0};
            for (int i = -radius; i <= radius; i++) {
                const float* v = &values[(static_cast<size_t>(y) * w + std::clamp(x + i, 0, w - 1)) * 3];
                for (int c = 0; c < 3; c++) acc[c] += v[c] * kernel[i + radius];
            }
            for (int c = 0; c < 3; c++) tmp[(static_cast<size_t>(y) * w + x) * 3 + c] = acc[c];
        }
    }
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            float acc[3] = {0, 0, 0};
            for (int i = -radius; i <= radius; i++) {
                const float* v = &tmp[(static_cast<size_t>(std::clamp(y + i, 0, h - 1)) * w + x) * 3];
                for (int c = 0; c < 3; c++) acc[c] += v[c] * kernel[i + radius];
            }
            for (int c = 0; c < 3; c++) values[(static_cast<size_t>(y) * w + x) * 3 + c] = acc[c];
        }
    }
}

/**
 * Brings the broad tones of [out] (RGBA, kScale times [w] x [h]) back to those of [in] (RGBA, w x h,
 * [stride] bytes a row), keeping the detail the model added. Real-ESRGAN darkens textured areas:
 * bricks and leaves came out about 5 levels darker on average, on the CPU in fp32 as on the GPU.
 * The difference between the input and the output shrunk back to its size, blurred so that only
 * tones are left, is enlarged and added to the output.
 */
void keepTones(const uint8_t* in, int w, int h, int stride, uint8_t* out, int outW) {
    constexpr int k = Upscaler::kScale;
    std::vector<float> diff(static_cast<size_t>(w) * h * 3);
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            for (int c = 0; c < 3; c++) {
                int sum = 0;
                for (int dy = 0; dy < k; dy++) {
                    const uint8_t* row = out + (static_cast<size_t>(y * k + dy) * outW + x * k) * 4;
                    for (int dx = 0; dx < k; dx++) sum += row[dx * 4 + c];
                }
                diff[(static_cast<size_t>(y) * w + x) * 3 + c] = in[y * stride + x * 4 + c] - sum / float(k * k);
            }
        }
    }
    gaussianBlur(diff, w, h, 3.f);
    for (int Y = 0; Y < h * k; Y++) {
        const float fy = std::clamp((Y + 0.5f) / k - 0.5f, 0.f, float(h - 1));
        const int y0 = static_cast<int>(fy), y1 = std::min(y0 + 1, h - 1);
        const float wy = fy - y0;
        for (int X = 0; X < w * k; X++) {
            const float fx = std::clamp((X + 0.5f) / k - 0.5f, 0.f, float(w - 1));
            const int x0 = static_cast<int>(fx), x1 = std::min(x0 + 1, w - 1);
            const float wx = fx - x0;
            uint8_t* p = out + (static_cast<size_t>(Y) * outW + X) * 4;
            for (int c = 0; c < 3; c++) {
                auto at = [&](int x, int y) { return diff[(static_cast<size_t>(y) * w + x) * 3 + c]; };
                const float d = (at(x0, y0) * (1 - wx) + at(x1, y0) * wx) * (1 - wy) +
                                (at(x0, y1) * (1 - wx) + at(x1, y1) * wx) * wy;
                p[c] = static_cast<uint8_t>(std::clamp(p[c] + d + 0.5f, 0.f, 255.f));
            }
        }
    }
}
/**
 * Puts the transparency of [in] (w x h) into [out], [kScale] times larger, bilinearly. The model
 * enlarged the premultiplied colors, which are already dark where the photo is transparent; they
 * are kept within the new alpha so the result stays valid premultiplied RGBA.
 */
void restoreAlpha(const uint8_t* in, int w, int h, int stride, uint8_t* out, int outStride) {
    constexpr int k = Upscaler::kScale;
    for (int Y = 0; Y < h * k; Y++) {
        const float fy = std::clamp((Y + 0.5f) / k - 0.5f, 0.f, float(h - 1));
        const int y0 = static_cast<int>(fy), y1 = std::min(y0 + 1, h - 1);
        const float wy = fy - y0;
        uint8_t* row = out + static_cast<size_t>(Y) * outStride;
        for (int X = 0; X < w * k; X++) {
            const float fx = std::clamp((X + 0.5f) / k - 0.5f, 0.f, float(w - 1));
            const int x0 = static_cast<int>(fx), x1 = std::min(x0 + 1, w - 1);
            const float wx = fx - x0;
            auto at = [&](int x, int y) { return float(in[y * stride + x * 4 + 3]); };
            const float a = (at(x0, y0) * (1 - wx) + at(x1, y0) * wx) * (1 - wy) + (at(x0, y1) * (1 - wx) + at(x1, y1) * wx) * wy;
            const uint8_t alpha = static_cast<uint8_t>(std::clamp(a + 0.5f, 0.f, 255.f));
            uint8_t* p = row + X * 4;
            for (int c = 0; c < 3; c++) p[c] = std::min(p[c], alpha);
            p[3] = alpha;
        }
    }
}
}  // namespace

bool blendWeights(const std::string& param, const std::vector<unsigned char>& first,
                  const std::vector<unsigned char>& second, float t, std::vector<unsigned char>* out) {
    if (first.size() != second.size()) return false;
    out->resize(first.size());
    size_t at = 0;
    auto fp32 = [&](int count) {
        const size_t bytes = static_cast<size_t>(count) * 4;
        if (count < 0 || at + bytes > first.size()) return false;
        for (int i = 0; i < count; i++) {
            float a, b;
            std::memcpy(&a, &first[at + i * 4], 4);
            std::memcpy(&b, &second[at + i * 4], 4);
            const float v = a * t + b * (1 - t);
            std::memcpy(&(*out)[at + i * 4], &v, 4);
        }
        at += bytes;
        return true;
    };
    auto fp16 = [&](int count) {
        uint32_t tagA, tagB;
        if (count < 0 || at + 4 > first.size()) return false;
        std::memcpy(&tagA, &first[at], 4);
        std::memcpy(&tagB, &second[at], 4);
        if (tagA != kFp16Tag || tagB != kFp16Tag) return false;
        std::memcpy(&(*out)[at], &first[at], 4);
        at += 4;
        const size_t bytes = (static_cast<size_t>(count) * 2 + 3) / 4 * 4;
        if (at + bytes > first.size()) return false;
        std::memcpy(&(*out)[at], &first[at], bytes);  // keeps the alignment padding
        for (int i = 0; i < count; i++) {
            unsigned short a, b;
            std::memcpy(&a, &first[at + i * 2], 2);
            std::memcpy(&b, &second[at + i * 2], 2);
            const float v = ncnn::float16_to_float32(a) * t + ncnn::float16_to_float32(b) * (1 - t);
            const unsigned short h = ncnn::float32_to_float16(v);
            std::memcpy(&(*out)[at + i * 2], &h, 2);
        }
        at += bytes;
        return true;
    };
    std::istringstream lines(param);
    std::string line;
    int row = 0;
    while (std::getline(lines, line)) {
        if (row++ < 2) continue;  // magic number, layer and blob counts
        std::istringstream words(line);
        std::vector<std::string> tokens;
        for (std::string w; words >> w;) tokens.push_back(w);
        if (tokens.empty()) continue;
        if (tokens[0] == "Convolution") {
            if (!fp16(field(tokens, "6", 0))) return false;
            if (field(tokens, "5", 0) != 0 && !fp32(field(tokens, "0", 0))) return false;
        } else if (tokens[0] == "PReLU") {
            if (!fp32(field(tokens, "0", 0))) return false;
        } else if (tokens[0] != "Input" && tokens[0] != "Split" && tokens[0] != "PixelShuffle" &&
                   tokens[0] != "Interp" && tokens[0] != "BinaryOp") {
            return false;  // a layer with weights this does not know how to read
        }
    }
    return at == first.size();
}

Upscaler::Upscaler() = default;

Upscaler::~Upscaler() {
    net_.reset();
}

bool Upscaler::load(const std::string& param, std::vector<unsigned char> model, const std::vector<unsigned char>& weak,
                    float denoise, bool gpu, std::string* error) {
    net_ = std::make_unique<ncnn::Net>();
    model_ = std::move(model);
    if (!weak.empty() && denoise < 1.f) {
        std::vector<unsigned char> mixed;
        if (!blendWeights(param, model_, weak, std::clamp(denoise, 0.f, 1.f), &mixed)) {
            *error = "The two sets of model weights do not match";
            return false;
        }
        model_ = std::move(mixed);
    }
#if NCNN_VULKAN
    gpu_ = gpu && ncnn::get_gpu_count() > 0;
#else
    (void)gpu;
    gpu_ = false;
#endif
    net_->opt.use_vulkan_compute = gpu_;
    // ncnn's subgroup shaders compute wrong values on some GPUs: on a Galaxy A52s (Adreno 642L)
    // SCUNet came out with lost colours and a grid pattern, on the GPU only. Without them it is
    // right there and costs about a third more time.
    net_->opt.use_subgroup_ops = false;
    net_->opt.use_fp16_packed = true;
    net_->opt.use_fp16_storage = true;
    // Half-precision math roughly doubles GPU speed; the result stays within a level or two of fp32.
    net_->opt.use_fp16_arithmetic = gpu_;
    useSafeCpuKernels(*net_);
    if (net_->load_param_mem(param.c_str()) != 0) {
        *error = "Cannot read the model description";
        return false;
    }
    if (net_->load_model(model_.data()) == 0) {
        *error = "Cannot read the model weights";
        return false;
    }
    return true;
}

bool Upscaler::run(const uint8_t* rgba, int w, int h, int stride, uint8_t* out, int outStride, bool alpha,
                   const std::atomic<bool>* cancel, std::string* error) {
    if (!net_) {
        *error = "Model not loaded";
        return false;
    }
    // Shared by the tiles and given back after the last one.
    RunMemory memory(*net_);
    std::vector<uint8_t> tileOut;
    for (int ty = 0; ty < h; ty += kTile) {
        for (int tx = 0; tx < w; tx += kTile) {
            if (cancel != nullptr && cancel->load()) {
                *error = "Cancelled";
                return false;
            }
            const int tw = std::min(kTile, w - tx);
            const int th = std::min(kTile, h - ty);
            const int x0 = std::max(0, tx - kPad);
            const int y0 = std::max(0, ty - kPad);
            const int x1 = std::min(w, tx + tw + kPad);
            const int y1 = std::min(h, ty + th + kPad);

            ncnn::Mat in = ncnn::Mat::from_pixels(rgba + y0 * stride + x0 * 4, ncnn::Mat::PIXEL_RGBA2RGB,
                                                  x1 - x0, y1 - y0, stride);
            scale(in, 1 / 255.f);
            ncnn::Extractor ex = net_->create_extractor();
            memory.attach(ex);
            ex.input("in0", in);
            ncnn::Mat result;
            if (ex.extract("out0", result) != 0) {
                *error = "Inference failed";
                return false;
            }
            scale(result, 255.f);

            const int rw = result.w;
            tileOut.resize(static_cast<size_t>(rw) * result.h * 4);
            result.to_pixels(tileOut.data(), ncnn::Mat::PIXEL_RGB2RGBA, rw * 4);
            if (rw == (x1 - x0) * kScale && result.h == (y1 - y0) * kScale) {
                keepTones(rgba + y0 * stride + x0 * 4, x1 - x0, y1 - y0, stride, tileOut.data(), rw);
            }

            // Copy the tile without its padding.
            const int ox = (tx - x0) * kScale;
            const int oy = (ty - y0) * kScale;
            for (int y = 0; y < th * kScale; y++) {
                const uint8_t* src = tileOut.data() + (static_cast<size_t>(oy + y) * rw + ox) * 4;
                uint8_t* dst = out + static_cast<size_t>(ty * kScale + y) * outStride + tx * kScale * 4;
                std::copy(src, src + tw * kScale * 4, dst);
            }
        }
    }
    if (alpha) restoreAlpha(rgba, w, h, stride, out, outStride);
    return true;
}

}  // namespace photograin
