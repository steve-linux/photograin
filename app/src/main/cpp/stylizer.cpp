// SPDX-License-Identifier: GPL-3.0-or-later
#include "stylizer.h"

#include <algorithm>
#include <cmath>

#include "net.h"
#include "ncnn_cpu.h"
#include "run_memory.h"
#if NCNN_VULKAN
#include "gpu.h"
#endif

namespace photograin {

namespace {

/**
 * The mean of [src] ([w] x [h], one value a pixel) over the box of [r] pixels around each pixel,
 * counting only the pixels inside the image, into [dst] (not [src]): what the depthwise
 * convolutions of DCT-Net's guided filter, divided by the same convolution of ones, compute.
 */
void boxMean(const float* src, int w, int h, int r, float* dst) {
    std::vector<float> rows(static_cast<size_t>(w) * h);
    std::vector<double> acc(static_cast<size_t>(w) + 1);
    for (int y = 0; y < h; y++) {
        const float* s = src + static_cast<size_t>(y) * w;
        acc[0] = 0.0;
        for (int x = 0; x < w; x++) acc[x + 1] = acc[x] + s[x];
        float* d = rows.data() + static_cast<size_t>(y) * w;
        for (int x = 0; x < w; x++) {
            const int a = std::max(0, x - r), b = std::min(w, x + r + 1);
            d[x] = static_cast<float>(acc[b] - acc[a]);
        }
    }
    std::vector<double> col(static_cast<size_t>(h) + 1);
    for (int x = 0; x < w; x++) {
        col[0] = 0.0;
        for (int y = 0; y < h; y++) col[y + 1] = col[y] + rows[static_cast<size_t>(y) * w + x];
        const int cw = std::min(w, x + r + 1) - std::max(0, x - r);
        for (int y = 0; y < h; y++) {
            const int a = std::max(0, y - r), b = std::min(h, y + r + 1);
            dst[static_cast<size_t>(y) * w + x] = static_cast<float>((col[b] - col[a]) / (cw * (b - a)));
        }
    }
}

/**
 * The averaged a and b of the guided filter of [p] guided by [guide] (one channel each, [w] x
 * [h]), box radius [r]: p ≈ a * guide + b.
 */
void guidedCoefficients(const float* guide, const float* p, int w, int h, int r, float eps, float* a, float* b) {
    const size_t n = static_cast<size_t>(w) * h;
    std::vector<float> mI(n), mp(n), mIp(n), mII(n), tmp(n);
    boxMean(guide, w, h, r, mI.data());
    boxMean(p, w, h, r, mp.data());
    for (size_t i = 0; i < n; i++) tmp[i] = guide[i] * p[i];
    boxMean(tmp.data(), w, h, r, mIp.data());
    for (size_t i = 0; i < n; i++) tmp[i] = guide[i] * guide[i];
    boxMean(tmp.data(), w, h, r, mII.data());
    // mIp and mII become a and b, then their means.
    for (size_t i = 0; i < n; i++) {
        const float var = mII[i] - mI[i] * mI[i];
        const float cov = mIp[i] - mI[i] * mp[i];
        const float ai = cov / (var + eps);
        mIp[i] = ai;
        mII[i] = mp[i] - ai * mI[i];
    }
    boxMean(mIp.data(), w, h, r, a);
    boxMean(mII.data(), w, h, r, b);
}

/** A Gaussian blur of one channel with deviation [sigma], edges repeated. */
void gaussian(const float* src, int w, int h, float sigma, float* dst) {
    const int r = std::max(1, static_cast<int>(std::ceil(sigma * 3.f)));
    std::vector<float> k(2 * r + 1);
    float sum = 0.f;
    for (int i = -r; i <= r; i++) sum += k[i + r] = std::exp(-0.5f * i * i / (sigma * sigma));
    for (float& v : k) v /= sum;
    std::vector<float> tmp(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; y++) {
        const float* s = src + static_cast<size_t>(y) * w;
        for (int x = 0; x < w; x++) {
            float v = 0.f;
            for (int i = -r; i <= r; i++) v += k[i + r] * s[std::clamp(x + i, 0, w - 1)];
            tmp[static_cast<size_t>(y) * w + x] = v;
        }
    }
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            float v = 0.f;
            for (int i = -r; i <= r; i++) v += k[i + r] * tmp[static_cast<size_t>(std::clamp(y + i, 0, h - 1)) * w + x];
            dst[static_cast<size_t>(y) * w + x] = v;
        }
    }
}

/**
 * One pass of a bilateral filter of the RGB floats [src] along rows ([dx] = 1) or columns
 * ([dy] = 1) into [dst]: neighbours count by their distance and by how different their colour is.
 */
void bilateralPass(const float* src, int w, int h, bool columns, float sigmaSpace, float sigmaColor, float* dst) {
    const int r = static_cast<int>(std::ceil(sigmaSpace * 2.f));
    std::vector<float> space(2 * r + 1);
    for (int i = -r; i <= r; i++) space[i + r] = std::exp(-0.5f * i * i / (sigmaSpace * sigmaSpace));
    const float colorScale = -0.5f / (sigmaColor * sigmaColor);
    for (int y = 0; y < h; y++) {
        for (int x = 0; x < w; x++) {
            const float* c = src + (static_cast<size_t>(y) * w + x) * 3;
            float sum[3] = {0.f, 0.f, 0.f};
            float total = 0.f;
            for (int i = -r; i <= r; i++) {
                const int nx = columns ? x : std::clamp(x + i, 0, w - 1);
                const int ny = columns ? std::clamp(y + i, 0, h - 1) : y;
                const float* q = src + (static_cast<size_t>(ny) * w + nx) * 3;
                const float d0 = q[0] - c[0], d1 = q[1] - c[1], d2 = q[2] - c[2];
                const float wt = space[i + r] * std::exp(colorScale * (d0 * d0 + d1 * d1 + d2 * d2));
                sum[0] += wt * q[0];
                sum[1] += wt * q[1];
                sum[2] += wt * q[2];
                total += wt;
            }
            float* o = dst + (static_cast<size_t>(y) * w + x) * 3;
            for (int k = 0; k < 3; k++) o[k] = sum[k] / total;
        }
    }
}

float luma(const float* p) { return 0.299f * p[0] + 0.587f * p[1] + 0.114f * p[2]; }

}  // namespace

std::vector<int> Stylizer::tileOrigins(int n) {
    std::vector<int> origins;
    if (n <= kTile + 2 * kMargin) {
        origins.push_back(0);
        return origins;
    }
    for (int p = 0; p < n; p += kTile) origins.push_back(p);
    return origins;
}

Stylizer::Stylizer() = default;

Stylizer::~Stylizer() {
    net_.reset();
}

bool Stylizer::loadFiles(const std::string& paramPath, const std::string& modelPath, Kind kind, bool gpu,
                         std::string* error) {
    kind_ = kind;
    net_ = std::make_unique<ncnn::Net>();
#if NCNN_VULKAN
    gpu_ = gpu && ncnn::get_gpu_count() > 0;
#else
    (void)gpu;
    gpu_ = false;
#endif
    net_->opt.use_vulkan_compute = gpu_;
    // As for SCUNet: ncnn's subgroup shaders compute wrong values on some GPUs.
    net_->opt.use_subgroup_ops = false;
    // Activations stay within a few hundred (Fast Neural Style) or a few units (DCT-Net): half
    // precision storage is safe and halves the memory of the large first layers.
    net_->opt.use_fp16_packed = true;
    net_->opt.use_fp16_storage = true;
    net_->opt.use_fp16_arithmetic = false;
    useSafeCpuKernels(*net_);
    if (net_->load_param(paramPath.c_str()) != 0) {
        *error = "Cannot read the style description";
        return false;
    }
    if (net_->load_model(modelPath.c_str()) != 0) {
        *error = "Cannot read the style weights";
        return false;
    }
    return true;
}

int Stylizer::runCount(int w, int h) const {
    if (kind_ == kPainting) return 1;
    return static_cast<int>(tileOrigins(w).size() * tileOrigins(h).size());
}

bool Stylizer::run(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
                   std::string* error) {
    error->clear();
    if (!net_) {
        *error = "Model not loaded";
        return false;
    }
    if (kind_ == kCartoon) return runCartoon(rgb, w, h, out, progress, error);
    if (!progress(0, 1)) return false;
    if (!runPainting(rgb, w, h, out, error)) return false;
    return progress(1, 1);
}

bool Stylizer::runCartoon(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
                          std::string* error) {
    const std::vector<int> xs = tileOrigins(w);
    const std::vector<int> ys = tileOrigins(h);
    const bool single = xs.size() == 1 && ys.size() == 1;
    const int total = static_cast<int>(xs.size() * ys.size());
    // The result is built apart from the input, which may be the same buffer.
    std::vector<float> result(static_cast<size_t>(w) * h * 3);
    RunMemory memory(*net_);
    int done = 0;
    if (!progress(done, total)) return false;
    for (int y0 : ys) {
        for (int x0 : xs) {
            // What the tile sees: its core and the margin, within the photo, from the model's grid.
            const int cx1 = single ? w : std::min(w, x0 + kTile);
            const int cy1 = single ? h : std::min(h, y0 + kTile);
            const int rx0 = single ? 0 : std::max(0, x0 - kMargin);
            const int ry0 = single ? 0 : std::max(0, y0 - kMargin);
            const int rx1 = single ? w : std::min(w, cx1 + kMargin);
            const int ry1 = single ? h : std::min(h, cy1 + kMargin);
            const int rw = rx1 - rx0, rh = ry1 - ry0;
            // White beyond the photo up to a multiple of 16, as DCT-Net's own code pads it: the
            // model halves the size twice, and near the edge the padding shows in the result.
            const int pw = (rw + 15) / 16 * 16, ph = (rh + 15) / 16 * 16;
            ncnn::Mat in(pw, ph, 3);
            in.fill(1.f);
            for (int c = 0; c < 3; c++) {
                float* p = in.channel(c);
                // BGR for the model.
                const int src = 2 - c;
                for (int y = 0; y < rh; y++) {
                    const float* row = rgb + (static_cast<size_t>(ry0 + y) * w + rx0) * 3;
                    for (int x = 0; x < rw; x++) p[y * pw + x] = std::clamp(row[x * 3 + src], 0.f, 1.f) * 2.f - 1.f;
                }
            }
            ncnn::Mat raw;
            {
                ncnn::Extractor ex = net_->create_extractor();
                memory.attach(ex);
                ex.input("in0", in);
                if (ex.extract("out0", raw) != 0 || raw.w != pw || raw.h != ph || raw.c != 3) {
                    *error = "Inference failed";
                    return false;
                }
                raw = raw.clone();
            }
            // The guided filter at the end of DCT-Net's graph: radius 1, eps 0.005, over -1..1.
            std::vector<float> a(static_cast<size_t>(pw) * ph), b(a.size());
            for (int c = 0; c < 3; c++) {
                const float* guide = in.channel(c);
                guidedCoefficients(guide, raw.channel(c), pw, ph, 1, 0.005f, a.data(), b.data());
                const int dst = 2 - c;
                for (int y = y0; y < cy1; y++) {
                    for (int x = x0; x < cx1; x++) {
                        const int i = (y - ry0) * pw + (x - rx0);
                        const float v = std::clamp(a[i] * guide[i] + b[i], -0.999999f, 0.999999f);
                        result[(static_cast<size_t>(y) * w + x) * 3 + dst] = (v + 1.f) * 0.5f;
                    }
                }
            }
            if (!progress(++done, total)) return false;
        }
    }
    std::copy(result.begin(), result.end(), out);
    return true;
}

bool Stylizer::runPainting(const float* rgb, int w, int h, float* out, std::string* error) {
    RunMemory memory(*net_);
    // The model halves the size twice and doubles it back: mirrored beyond the photo up to a
    // multiple of 4, as its own convolutions pad.
    const int pw = (w + 3) / 4 * 4, ph = (h + 3) / 4 * 4;
    const auto mirror = [](int i, int n) { return i < n ? i : std::max(0, 2 * n - 2 - i); };
    ncnn::Mat in(pw, ph, 3);
    for (int c = 0; c < 3; c++) {
        float* p = in.channel(c);
        for (int y = 0; y < ph; y++) {
            const float* row = rgb + static_cast<size_t>(mirror(y, h)) * w * 3;
            for (int x = 0; x < pw; x++) p[y * pw + x] = std::clamp(row[mirror(x, w) * 3 + c], 0.f, 1.f) * 255.f;
        }
    }
    ncnn::Extractor ex = net_->create_extractor();
    memory.attach(ex);
    ex.input("in0", in);
    ncnn::Mat result;
    if (ex.extract("out0", result) != 0 || result.w != pw || result.h != ph || result.c != 3) {
        *error = "Inference failed";
        return false;
    }
    for (int c = 0; c < 3; c++) {
        const float* r = result.channel(c);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                out[(static_cast<size_t>(y) * w + x) * 3 + c] = std::clamp(r[y * pw + x] / 255.f, 0.f, 1.f);
            }
        }
    }
    return true;
}

void comicFilter(const float* rgb, int w, int h, float* out, float lines, float colors) {
    const size_t n = static_cast<size_t>(w) * h;
    // Sizes for a photo of about 1280 pixels on the long side, as the styles are worked out.
    const float scale = std::max(w, h) / 1280.f;
    std::vector<float> a(rgb, rgb + n * 3), b(n * 3);
    for (float& v : a) v = std::clamp(v, 0.f, 1.f);
    std::vector<float> light(n), soft(n), wide(n);
    // Smoothing that keeps edges; the contours come from the image after the first passes, as
    // in Winnemöller et al., so they follow shapes and not the texture.
    constexpr int kPasses = 4;
    for (int pass = 0; pass < kPasses; pass++) {
        bilateralPass(a.data(), w, h, false, 3.f * scale, 0.12f, b.data());
        bilateralPass(b.data(), w, h, true, 3.f * scale, 0.12f, a.data());
        if (pass == 1) {
            for (size_t i = 0; i < n; i++) light[i] = luma(&a[i * 3]);
        }
    }
    // Contours: a difference of Gaussians of the lightness, dark where it changes.
    const float sigma = std::max(0.8f, 1.4f * scale);
    gaussian(light.data(), w, h, sigma, soft.data());
    gaussian(light.data(), w, h, sigma * 1.6f, wide.data());
    // Bands of lightness, with soft steps.
    const float bands = 3.f + std::clamp(colors, 0.f, 1.f) * 9.f;
    const float step = 1.f / bands;
    const float sharp = 10.f * bands;
    const float strength = std::clamp(lines, 0.f, 1.f);
    for (size_t i = 0; i < n; i++) {
        float* p = &a[i * 3];
        const float l = luma(p);
        const float nearest = std::round(l / step) * step;
        const float q = nearest + 0.5f * step * std::tanh(sharp * (l - nearest));
        const float ratio = l > 1e-4f ? q / l : 1.f;
        const float d = soft[i] - 0.98f * wide[i];
        const float edge = d > 0.f ? 1.f : 1.f + std::tanh(400.f * d);
        const float dark = 1.f - strength * (1.f - edge);
        for (int c = 0; c < 3; c++) {
            const float v = l > 1e-4f ? p[c] * ratio : q;
            out[i * 3 + c] = std::clamp(v, 0.f, 1.f) * dark;
        }
    }
}

void styleMaps(const float* guide, const float* styled, int w, int h, int radius, float eps, float* maps) {
    const size_t n = static_cast<size_t>(w) * h;
    std::vector<float> g(n), p(n), a(n), b(n);
    for (int c = 0; c < 3; c++) {
        for (size_t i = 0; i < n; i++) {
            g[i] = std::clamp(guide[i * 3 + c], 0.f, 1.f);
            p[i] = styled[i * 3 + c];
        }
        guidedCoefficients(g.data(), p.data(), w, h, radius, eps, a.data(), b.data());
        for (size_t i = 0; i < n; i++) {
            maps[i * 6 + c] = a[i];
            maps[i * 6 + 3 + c] = b[i];
        }
    }
}

void applyStyleMaps(const float* maps, int mw, int mh, float* rgb, int w, int h, double x0, double y0, double sx,
                    double sy, float amount) {
    const float t = std::clamp(amount, 0.f, 1.f);
    std::vector<int> xa(w), xb(w);
    std::vector<float> xf(w);
    for (int x = 0; x < w; x++) {
        const double mx = std::clamp(x0 + x * sx, 0.0, static_cast<double>(mw - 1));
        xa[x] = static_cast<int>(mx);
        xb[x] = std::min(mw - 1, xa[x] + 1);
        xf[x] = static_cast<float>(mx - xa[x]);
    }
    for (int y = 0; y < h; y++) {
        const double my = std::clamp(y0 + y * sy, 0.0, static_cast<double>(mh - 1));
        const int ya = static_cast<int>(my);
        const int yb = std::min(mh - 1, ya + 1);
        const float fy = static_cast<float>(my - ya);
        const float* ra = maps + static_cast<size_t>(ya) * mw * 6;
        const float* rb = maps + static_cast<size_t>(yb) * mw * 6;
        float* row = rgb + static_cast<size_t>(y) * w * 3;
        for (int x = 0; x < w; x++) {
            const float fx = xf[x];
            const float* p00 = ra + xa[x] * 6;
            const float* p01 = ra + xb[x] * 6;
            const float* p10 = rb + xa[x] * 6;
            const float* p11 = rb + xb[x] * 6;
            for (int c = 0; c < 3; c++) {
                const auto at = [&](int k) {
                    const float top = p00[k] + (p01[k] - p00[k]) * fx;
                    const float bottom = p10[k] + (p11[k] - p10[k]) * fx;
                    return top + (bottom - top) * fy;
                };
                const float v = row[x * 3 + c];
                const float styledValue = std::clamp(at(c) * std::clamp(v, 0.f, 1.f) + at(3 + c), 0.f, 1.f);
                row[x * 3 + c] = v + (styledValue - v) * t;
            }
        }
    }
}

}  // namespace photograin
