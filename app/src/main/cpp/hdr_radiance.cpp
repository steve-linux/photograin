// SPDX-License-Identifier: GPL-3.0-or-later
#include "hdr_radiance.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "dng_writer.h"

namespace photograin {

namespace {

/** A channel counts as clipped from here on (linear, 1 = the sensor's white). */
constexpr float kClip = 0.92f;
/** Frames whose estimate strays this far from the reference's are taken for moving things. */
constexpr float kGhost = 0.4f;

float halfToFloat(uint16_t h) {
    const uint32_t sign = uint32_t(h & 0x8000u) << 16;
    uint32_t exp = (h >> 10) & 0x1fu;
    uint32_t mant = h & 0x3ffu;
    uint32_t bits;
    if (exp == 0) {
        if (mant == 0) {
            bits = sign;
        } else {
            exp = 127 - 15 + 1;
            while ((mant & 0x400u) == 0) {
                mant <<= 1;
                --exp;
            }
            bits = sign | (exp << 23) | ((mant & 0x3ffu) << 13);
        }
    } else if (exp == 31) {
        bits = sign | 0x7f800000u | (mant << 13);
    } else {
        bits = sign | ((exp + 127 - 15) << 23) | (mant << 13);
    }
    float f;
    std::memcpy(&f, &bits, sizeof f);
    return f;
}

uint16_t floatToHalf(float f) {
    uint32_t x;
    std::memcpy(&x, &f, sizeof x);
    const uint32_t sign = (x >> 16) & 0x8000u;
    const int exp = static_cast<int>((x >> 23) & 0xffu) - 127 + 15;
    uint32_t mant = x & 0x7fffffu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x800000u;
        const int shift = 14 - exp;
        uint32_t h = mant >> shift;
        if ((mant >> (shift - 1)) & 1u) ++h;
        return static_cast<uint16_t>(sign | h);
    }
    if (exp >= 31) return static_cast<uint16_t>(sign | 0x7bffu);  // largest finite
    uint32_t h = sign | (static_cast<uint32_t>(exp) << 10) | (mant >> 13);
    if (mant & 0x1000u) ++h;
    return static_cast<uint16_t>(h);
}

/** RGB of frame [k] at aligned position (x, y). */
void pixel(const std::vector<HdrSource>& sources, const HdrResult& r, size_t k, int x, int y, float rgb[3]) {
    const HdrSource& s = sources[k];
    const int sx = std::clamp(r.x + r.dx[k] + x, 0, s.width - 1);
    const int sy = std::clamp(r.y + r.dy[k] + y, 0, s.height - 1);
    const uint8_t* row = static_cast<const uint8_t*>(s.pixels) + size_t(sy) * s.stride;
    if (s.half) {
        const uint16_t* p = reinterpret_cast<const uint16_t*>(row) + size_t(sx) * 4;
        for (int c = 0; c < 3; ++c) rgb[c] = halfToFloat(p[c]);
    } else {
        // 8-bit frames are sRGB-encoded; linearize them so the merge stays physical.
        const uint8_t* p = row + size_t(sx) * 4;
        for (int c = 0; c < 3; ++c) {
            const float v = p[c] / 255.f;
            rgb[c] = v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
        }
    }
}

float luminance(const float rgb[3]) { return 0.25f * rgb[0] + 0.5f * rgb[1] + 0.25f * rgb[2]; }

float maxOf(const float rgb[3]) { return std::max({rgb[0], rgb[1], rgb[2]}); }

}  // namespace

bool planRadiance(const std::vector<HdrSource>& sources, const HdrResult& r, bool deghost, RadianceMerge* plan,
                  const HdrProgress& progress) {
    const size_t n = sources.size();
    const size_t ref = static_cast<size_t>(std::clamp(r.reference, 0, static_cast<int>(n) - 1));
    plan->ratio.assign(n, 1.f);
    std::vector<float> ratios;
    for (size_t k = 0; k < n; ++k) {
        if (k == ref) continue;
        ratios.clear();
        float a[3], b[3];
        for (int y = 0; y < r.height; y += 4) {
            for (int x = 0; x < r.width; x += 4) {
                pixel(sources, r, ref, x, y, a);
                pixel(sources, r, k, x, y, b);
                if (maxOf(a) >= kClip || maxOf(b) >= kClip) continue;
                const float la = luminance(a), lb = luminance(b);
                if (la < 0.01f || lb < 0.01f) continue;
                ratios.push_back(lb / la);
            }
        }
        if (ratios.size() >= 64) {
            std::nth_element(ratios.begin(), ratios.begin() + ratios.size() / 2, ratios.end());
            plan->ratio[k] = std::clamp(ratios[ratios.size() / 2], 1.f / 4096, 4096.f);
        }
        if (progress && !progress(0.3f * (k + 1) / n)) return false;
    }
    std::vector<float> row(size_t(r.width) * 3);
    float peak = 1;
    for (int y = 0; y < r.height; ++y) {
        radianceRow(sources, r, *plan, deghost, y, row.data());
        for (float v : row) peak = std::max(peak, v);
        if (progress && (y & 63) == 0 && !progress(0.3f + 0.2f * y / r.height)) return false;
    }
    plan->peak = peak;
    return true;
}

void radianceRow(const std::vector<HdrSource>& sources, const HdrResult& r, const RadianceMerge& plan, bool deghost,
                 int y, float* rgb) {
    const size_t n = sources.size();
    const size_t ref = static_cast<size_t>(std::clamp(r.reference, 0, static_cast<int>(n) - 1));
    const size_t darkest = static_cast<size_t>(std::min_element(plan.ratio.begin(), plan.ratio.end()) - plan.ratio.begin());
    float v[3], refV[3];
    for (int x = 0; x < r.width; ++x) {
        pixel(sources, r, ref, x, y, refV);
        const float refMax = maxOf(refV);
        const float refLum = luminance(refV);
        const bool refGood = refMax < kClip && refLum > 0.01f;
        double sum[3] = {0, 0, 0};
        double weights = 0;
        for (size_t k = 0; k < n; ++k) {
            if (k == ref) {
                std::copy(refV, refV + 3, v);
            } else {
                pixel(sources, r, k, x, y, v);
            }
            const float m = maxOf(v);
            // Fades out toward the clip, so no edge shows where a frame stops counting.
            const float unclipped = std::clamp((kClip - m) / 0.12f, 0.f, 1.f);
            if (unclipped <= 0) continue;
            const float ratio = plan.ratio[k];
            if (deghost && k != ref && refGood) {
                const float estimate = luminance(v) / ratio;
                if (std::fabs(estimate - refLum) > kGhost * (refLum + 0.002f)) continue;
            }
            // More light means less noise: weight each frame by its exposure.
            const double w = double(ratio) * unclipped;
            for (int c = 0; c < 3; ++c) sum[c] += w * (v[c] / ratio);
            weights += w;
        }
        float* out = rgb + size_t(x) * 3;
        if (weights > 0) {
            for (int c = 0; c < 3; ++c) out[c] = static_cast<float>(std::max(sum[c] / weights, 0.0));
        } else {
            // Clipped everywhere: the darkest frame is the best there is.
            pixel(sources, r, darkest, x, y, v);
            for (int c = 0; c < 3; ++c) out[c] = v[c] / plan.ratio[darkest];
        }
    }
}

bool writeRadianceDng(std::FILE* file, const std::vector<HdrSource>& sources, const HdrResult& alignment,
                      bool deghost, const char* make, const char* model, int orientation,
                      const HdrProgress& progress) {
    if (sources.empty() || alignment.width <= 0 || alignment.height <= 0) return false;
    RadianceMerge plan;
    if (!planRadiance(sources, alignment, deghost, &plan, progress)) return false;
    DngImage meta;
    meta.width = alignment.width;
    meta.height = alignment.height;
    meta.samples = 3;
    // Samples are stored as a fraction of the peak, because WhiteLevel must be an integer.
    meta.white = 1;
    const float scale = 1 / std::max(plan.peak, 1.f);
    // The reference's brightness by default; the highlights above it stay in the file.
    meta.baselineExposure = std::log2(std::max(plan.peak, 1.f));
    // XYZ (D65) to linear Display P3, the primaries LibRaw developed the frames into.
    std::copy(kXyzToDisplayP3, kXyzToDisplayP3 + 9, meta.colorMatrix);
    meta.orientation = orientation;
    if (make != nullptr && *make) meta.make = make;
    if (model != nullptr && *model) meta.model = model;
    meta.software = "Photograin HDR";
    std::vector<float> row(size_t(alignment.width) * 3);
    bool cancelled = false;
    const bool ok = writeDngRows(file, meta, DngSample::HALF, [&](int y, uint8_t* bytes) {
        if (cancelled) return;
        radianceRow(sources, alignment, plan, deghost, y, row.data());
        auto* out = reinterpret_cast<uint16_t*>(bytes);
        for (size_t i = 0; i < row.size(); ++i) out[i] = floatToHalf(row[i] * scale);
        if (progress && (y & 63) == 0 && !progress(0.5f + 0.5f * y / alignment.height)) cancelled = true;
    });
    return ok && !cancelled;
}

}  // namespace photograin
