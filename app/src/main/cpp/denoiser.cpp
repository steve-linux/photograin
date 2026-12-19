// SPDX-License-Identifier: GPL-3.0-or-later
#include "denoiser.h"

#include <algorithm>

#include "gemm_conv.h"
#include "net.h"
#include "ncnn_cpu.h"
#include "run_memory.h"
#if NCNN_VULKAN
#include "gpu.h"
#endif

namespace photograin {

namespace {
/** [i] mirrored into 0..n-1 without repeating the edge pixel, for tiles larger than the image. */
int reflect(int i, int n) {
    if (n == 1) return 0;
    const int period = 2 * (n - 1);
    i %= period;
    if (i < 0) i += period;
    return i < n ? i : period - i;
}
}  // namespace

std::vector<int> Denoiser::tileOrigins(int n) {
    std::vector<int> origins;
    if (n <= kTile) {
        origins.push_back(0);
        return origins;
    }
    const int step = kTile - 2 * kOverlap;
    for (int p = 0; p + kTile < n; p += step) origins.push_back(p);
    origins.push_back(n - kTile);
    return origins;
}

float Denoiser::weight(int i, bool first, bool last) {
    const float ramp = 2.f * kOverlap;
    float w = 1.f;
    if (!first) w = std::min(w, (i + 0.5f) / ramp);
    if (!last) w = std::min(w, (kTile - i - 0.5f) / ramp);
    return w;
}

int Denoiser::tileCount(int w, int h) {
    return static_cast<int>(tileOrigins(w).size() * tileOrigins(h).size());
}

Denoiser::Denoiser() = default;

Denoiser::~Denoiser() {
    net_.reset();
}

bool Denoiser::loadFiles(const std::string& paramPath, const std::string& modelPath, bool gpu, std::string* error) {
    net_ = std::make_unique<ncnn::Net>();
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
    // Activations stay within a few hundred, so half-precision storage is safe and halves the
    // memory; the math stays in fp32, which keeps LayerNorm's sums of squares from overflowing
    // (within 0.2 levels of 255 of the CPU in fp32, against 2.5 with fp16 math).
    net_->opt.use_fp16_packed = true;
    net_->opt.use_fp16_storage = true;
    net_->opt.use_fp16_arithmetic = false;
    useSafeCpuKernels(*net_);
    // The linear layers as convolutions: ncnn's Gemm shader made half of each tile's time.
    if (gpu_) net_->register_custom_layer("Gemm", GemmAsConvolution::create, GemmAsConvolution::destroy);
    if (net_->load_param(paramPath.c_str()) != 0) {
        *error = "Cannot read the model description";
        return false;
    }
    if (net_->load_model(modelPath.c_str()) != 0) {
        *error = "Cannot read the model weights";
        return false;
    }
    return true;
}

bool Denoiser::run(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
                   std::string* error) {
    error->clear();
    if (!net_) {
        *error = "Model not loaded";
        return false;
    }
    const std::vector<int> xs = tileOrigins(w);
    const std::vector<int> ys = tileOrigins(h);
    const int total = static_cast<int>(xs.size() * ys.size());
    const size_t pixels = static_cast<size_t>(w) * h;
    // The result is built up apart from the input, which may be the same buffer.
    std::vector<float> sum(pixels * 3, 0.f);
    std::vector<float> weights(pixels, 0.f);
    // Shared by the tiles, which all need the same blobs, and given back after the last one.
    RunMemory memory(*net_);
    ncnn::Mat in(kTile, kTile, 3);
    int done = 0;
    if (!progress(done, total)) return false;
    for (size_t row = 0; row < ys.size(); row++) {
        for (size_t col = 0; col < xs.size(); col++) {
            const int x0 = xs[col];
            const int y0 = ys[row];
            // The tile, clamped to 0..1 for the model, mirrored past the edges of a small image.
            for (int c = 0; c < 3; c++) {
                float* p = in.channel(c);
                for (int y = 0; y < kTile; y++) {
                    const float* src = rgb + static_cast<size_t>(reflect(y0 + y, h)) * w * 3;
                    for (int x = 0; x < kTile; x++) {
                        p[y * kTile + x] = std::clamp(src[reflect(x0 + x, w) * 3 + c], 0.f, 1.f);
                    }
                }
            }
            ncnn::Extractor ex = net_->create_extractor();
            memory.attach(ex);
            ex.input("in0", in);
            ncnn::Mat result;
            if (ex.extract("out0", result) != 0 || result.w != kTile || result.h != kTile || result.c != 3) {
                *error = "Inference failed";
                return false;
            }
            const bool firstRow = row == 0, lastRow = row + 1 == ys.size();
            const bool firstCol = col == 0, lastCol = col + 1 == xs.size();
            const int th = std::min(kTile, h - y0);
            const int tw = std::min(kTile, w - x0);
            for (int y = 0; y < th; y++) {
                const float wy = weight(y, firstRow, lastRow);
                for (int x = 0; x < tw; x++) {
                    const float wt = wy * weight(x, firstCol, lastCol);
                    const size_t i = static_cast<size_t>(y0 + y) * w + x0 + x;
                    // Only the change the model makes, so values beyond 0..1 keep their headroom.
                    for (int c = 0; c < 3; c++) {
                        const float* r = result.channel(c);
                        const float* p = in.channel(c);
                        sum[i * 3 + c] += wt * (r[y * kTile + x] - p[y * kTile + x]);
                    }
                    weights[i] += wt;
                }
            }
            if (!progress(++done, total)) return false;
        }
    }
    for (size_t i = 0; i < pixels; i++) {
        const float wt = weights[i] > 0.f ? 1.f / weights[i] : 0.f;
        for (int c = 0; c < 3; c++) out[i * 3 + c] = rgb[i * 3 + c] + sum[i * 3 + c] * wt;
    }
    return true;
}

}  // namespace photograin
