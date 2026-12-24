// SPDX-License-Identifier: GPL-3.0-or-later
#include "lens_undistort.h"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <new>
#include <vector>

namespace photograin {

namespace {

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
    if (exp >= 31) return static_cast<uint16_t>(sign | 0x7c00u);
    uint32_t h = sign | (static_cast<uint32_t>(exp) << 10) | (mant >> 13);
    if (mant & 0x1000u) ++h;
    return static_cast<uint16_t>(h);
}

float toLinear(float c) { return c <= 0.04045f ? c / 12.92f : std::pow((c + 0.055f) / 1.055f, 2.4f); }
float toSrgb(float c) { return c <= 0.0031308f ? c * 12.92f : 1.055f * std::pow(c, 1 / 2.4f) - 0.055f; }

double projected(const LensUndistort& l, double r) {
    if (l.projection == 0 || l.focal <= 0) return r;
    const double f = l.focal;
    const double t = std::atan(r / f);
    switch (l.projection) {
        case 1: return f * t;
        case 2: return 2 * f * std::sin(t / 2);
        case 3: return 2 * f * std::tan(t / 2);
        case 4: return f * std::sin(t);
        default: return 1.47 * f * std::sin(0.713 * t);
    }
}

}  // namespace

bool undistort(const LensUndistort& lens, void* pixels, int width, int height, int stride, bool half) {
    if (pixels == nullptr || width <= 0 || height <= 0) return true;
    std::vector<float> src;
    try {
        src.resize(size_t(width) * height * 4);
    } catch (const std::bad_alloc&) {
        return false;
    }
    for (int y = 0; y < height; ++y) {
        const uint8_t* row = static_cast<const uint8_t*>(pixels) + size_t(y) * stride;
        float* out = src.data() + size_t(y) * width * 4;
        for (int i = 0; i < width * 4; ++i) {
            out[i] = half ? halfToFloat(reinterpret_cast<const uint16_t*>(row)[i]) : row[i] / 255.f;
        }
    }
    auto sample = [&](double u, double v, int c) {
        const double x = std::clamp(u * width - 0.5, 0.0, double(width - 1));
        const double y = std::clamp(v * height - 0.5, 0.0, double(height - 1));
        const int x0 = static_cast<int>(x), y0 = static_cast<int>(y);
        const int x1 = std::min(x0 + 1, width - 1), y1 = std::min(y0 + 1, height - 1);
        const float fx = static_cast<float>(x - x0), fy = static_cast<float>(y - y0);
        auto at = [&](int yy, int xx) { return src[(size_t(yy) * width + xx) * 4 + c]; };
        const float top = at(y0, x0) + (at(y0, x1) - at(y0, x0)) * fx;
        const float bottom = at(y1, x0) + (at(y1, x1) - at(y1, x0)) * fx;
        return top + (bottom - top) * fy;
    };
    const bool vignette = lens.vignette[0] != 0 || lens.vignette[1] != 0 || lens.vignette[2] != 0;
    for (int y = 0; y < height; ++y) {
        uint8_t* row = static_cast<uint8_t*>(pixels) + size_t(y) * stride;
        for (int x = 0; x < width; ++x) {
            // The same steps as lensPoint() and correctedColor() in the geometry shader.
            const double dx = ((x + 0.5) / width - 0.5) * lens.scale;
            const double dy = ((y + 0.5) / height - 0.5) * lens.scale;
            const double r = std::hypot(dx * lens.axisX, dy * lens.axisY);
            const double p = projected(lens, r);
            const double* d = lens.distortion;
            double gain = (((d[4] * p + d[3]) * p + d[2]) * p + d[1]) * p + d[0];
            if (r > 1e-9) gain *= p / r;
            const double gx = dx * gain, gy = dy * gain;
            const double rd = std::hypot(gx * lens.axisX, gy * lens.axisY);
            const double kr = lens.red[0] + rd * (lens.red[1] + rd * lens.red[2]);
            const double kb = lens.blue[0] + rd * (lens.blue[1] + rd * lens.blue[2]);
            float rgba[4] = {
                sample(0.5 + gx * kr, 0.5 + gy * kr, 0),
                sample(0.5 + gx, 0.5 + gy, 1),
                sample(0.5 + gx * kb, 0.5 + gy * kb, 2),
                sample(0.5 + gx, 0.5 + gy, 3),
            };
            if (vignette) {
                const double v2 = (rd * lens.vignetteScale) * (rd * lens.vignetteScale);
                const double falloff = 1 + v2 * (lens.vignette[0] + v2 * (lens.vignette[1] + v2 * lens.vignette[2]));
                const float divide = static_cast<float>(std::max(falloff, 0.25));
                for (int c = 0; c < 3; ++c) {
                    rgba[c] = lens.linear ? std::clamp(rgba[c] / divide, 0.f, 1.f)
                                          : toSrgb(std::clamp(toLinear(std::max(rgba[c], 0.f)) / divide, 0.f, 1.f));
                }
            }
            for (int c = 0; c < 4; ++c) {
                const float v = std::clamp(rgba[c], 0.f, 1.f);
                if (half) {
                    reinterpret_cast<uint16_t*>(row)[x * 4 + c] = floatToHalf(v);
                } else {
                    row[x * 4 + c] = static_cast<uint8_t>(std::lround(v * 255.f));
                }
            }
        }
    }
    return true;
}

}  // namespace photograin
