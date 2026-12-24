// SPDX-License-Identifier: GPL-3.0-or-later
#include "dng_opcodes.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace photograin {

namespace {

// Opcode IDs from the DNG specification, table "Opcode IDs".
constexpr uint32_t kWarpRectilinear = 1;
constexpr uint32_t kFixVignetteRadial = 3;
constexpr uint32_t kGainMap = 9;

/** Big-endian reader that stops, and remembers it, at the end of the data. */
class Reader {
public:
    Reader(const uint8_t* data, size_t size) : p_(data), end_(data + size) {}

    bool ok() const { return ok_; }
    size_t left() const { return static_cast<size_t>(end_ - p_); }

    uint32_t u32() {
        if (left() < 4) return fail();
        uint32_t v = (uint32_t(p_[0]) << 24) | (uint32_t(p_[1]) << 16) | (uint32_t(p_[2]) << 8) | p_[3];
        p_ += 4;
        return v;
    }

    float f32() {
        uint32_t bits = u32();
        float v;
        std::memcpy(&v, &bits, sizeof v);
        return v;
    }

    double f64() {
        uint64_t hi = u32();
        uint64_t lo = u32();
        uint64_t bits = (hi << 32) | lo;
        double v;
        std::memcpy(&v, &bits, sizeof v);
        return v;
    }

    void skip(size_t n) {
        if (left() < n) {
            fail();
            return;
        }
        p_ += n;
    }

private:
    uint32_t fail() {
        ok_ = false;
        p_ = end_;
        return 0;
    }

    const uint8_t* p_;
    const uint8_t* end_;
    bool ok_ = true;
};

bool finite(double v) { return std::isfinite(v); }

bool readGainMap(Reader& r, DngGainMap* m) {
    m->top = r.u32();
    m->left = r.u32();
    m->bottom = r.u32();
    m->right = r.u32();
    m->plane = r.u32();
    m->planes = r.u32();
    m->rowPitch = r.u32();
    m->colPitch = r.u32();
    m->pointsV = r.u32();
    m->pointsH = r.u32();
    m->spacingV = r.f64();
    m->spacingH = r.f64();
    m->originV = r.f64();
    m->originH = r.f64();
    m->mapPlanes = r.u32();
    if (!r.ok() || m->pointsV == 0 || m->pointsH == 0 || m->mapPlanes == 0 || m->rowPitch == 0 ||
        m->colPitch == 0 || m->bottom <= m->top || m->right <= m->left) {
        return false;
    }
    // Phones write maps of a few dozen points a side; this bounds a hostile file.
    const uint64_t count = uint64_t(m->pointsV) * m->pointsH * m->mapPlanes;
    if (count > (1u << 22) || count * 4 > r.left()) return false;
    if (!finite(m->spacingV) || !finite(m->spacingH) || !finite(m->originV) || !finite(m->originH)) return false;
    if ((m->pointsV > 1 && m->spacingV <= 0) || (m->pointsH > 1 && m->spacingH <= 0)) return false;
    m->gains.resize(static_cast<size_t>(count));
    for (float& g : m->gains) {
        g = r.f32();
        if (!std::isfinite(g) || g < 0) g = 1;
    }
    return r.ok();
}

/** Distance from (cy, cx) to the farthest corner of a height x width image. */
double farthestCorner(double cy, double cx, int height, int width) {
    const double dy = std::max(cy, height - cy);
    const double dx = std::max(cx, width - cx);
    return std::max(std::hypot(dy, dx), 1e-9);
}

}  // namespace

float DngGainMap::at(double v, double h, uint32_t p) const {
    p = std::min(p, mapPlanes - 1);
    auto axis = [](double pos, double origin, double spacing, uint32_t points, uint32_t* i0, double* f) {
        if (points < 2) {
            *i0 = 0;
            *f = 0;
            return;
        }
        double index = (pos - origin) / spacing;
        index = std::clamp(index, 0.0, double(points - 1));
        *i0 = std::min(static_cast<uint32_t>(index), points - 2);
        *f = index - *i0;
    };
    uint32_t v0, h0;
    double fv, fh;
    axis(v, originV, spacingV, pointsV, &v0, &fv);
    axis(h, originH, spacingH, pointsH, &h0, &fh);
    const uint32_t v1 = std::min(v0 + 1, pointsV - 1);
    const uint32_t h1 = std::min(h0 + 1, pointsH - 1);
    auto g = [&](uint32_t row, uint32_t col) { return double(gains[(size_t(row) * pointsH + col) * mapPlanes + p]); };
    const double top = g(v0, h0) + (g(v0, h1) - g(v0, h0)) * fh;
    const double bottom = g(v1, h0) + (g(v1, h1) - g(v1, h0)) * fh;
    return static_cast<float>(top + (bottom - top) * fv);
}

bool DngOpcodes::parse(const uint8_t* data, size_t size, int list) {
    if (data == nullptr || size < 4) return size == 0;
    Reader r(data, size);
    const uint32_t count = r.u32();
    for (uint32_t i = 0; i < count && r.ok(); ++i) {
        const uint32_t id = r.u32();
        r.u32();  // version
        r.u32();  // flags: optional, skip for preview; Photograin develops every opcode it knows
        const uint32_t bytes = r.u32();
        if (!r.ok() || bytes > r.left()) return false;
        Reader body(data + (size - r.left()), bytes);
        r.skip(bytes);
        if (id == kGainMap && (list == 2 || list == 3)) {
            DngGainMap map;
            if (!readGainMap(body, &map)) return false;
            (list == 2 ? gainMaps : rgbGainMaps).push_back(std::move(map));
        } else if (id == kFixVignetteRadial && list == 3) {
            DngVignette v;
            for (double& k : v.k) k = body.f64();
            v.cx = body.f64();
            v.cy = body.f64();
            if (!body.ok()) return false;
            if (std::all_of(std::begin(v.k), std::end(v.k), finite) && finite(v.cx) && finite(v.cy)) {
                vignettes.push_back(v);
            }
        } else if (id == kWarpRectilinear && list == 3) {
            DngWarp w;
            const uint32_t planes = body.u32();
            if (!body.ok() || planes == 0 || planes > 4) return false;
            w.planes.resize(planes);
            bool good = true;
            for (DngWarp::Plane& p : w.planes) {
                for (double& k : p.kr) good &= finite(k = body.f64());
                for (double& k : p.kt) good &= finite(k = body.f64());
            }
            w.cx = body.f64();
            w.cy = body.f64();
            if (!body.ok()) return false;
            if (good && finite(w.cx) && finite(w.cy)) warps.push_back(std::move(w));
        }
    }
    return r.ok();
}

void applyCfaCorrections(const DngOpcodes& opcodes, const CfaImage& image) {
    if (image.data == nullptr || image.width <= 0 || image.height <= 0) return;
    const int w = image.width;
    const int h = image.height;
    auto scale = [&](int row, int col, double gain) {
        uint16_t& s = image.data[size_t(row + image.top) * image.pitch + size_t(col + image.left)];
        const double black = image.black ? image.black(row, col) : 0.0;
        if (s <= black) return;
        const double v = black + (s - black) * gain;
        s = static_cast<uint16_t>(std::clamp(std::lround(v), 0l, 65535l));
    };
    auto applyMap = [&](const DngGainMap& m, bool rgbPlanes) {
        const int bottom = std::min<int64_t>(m.bottom, h);
        const int right = std::min<int64_t>(m.right, w);
        for (int row = static_cast<int>(m.top); row < bottom; row += static_cast<int>(m.rowPitch)) {
            const double v = double(row) / h;
            for (int col = static_cast<int>(m.left); col < right; col += static_cast<int>(m.colPitch)) {
                uint32_t plane = m.plane;
                if (rgbPlanes) {
                    // An RGB map's planes are red, green, blue; each photosite takes its color's.
                    int c = image.color ? image.color(row, col) : 1;
                    if (c == 3) c = 1;
                    if (c < static_cast<int>(m.plane) || c >= static_cast<int>(m.plane + m.planes)) continue;
                    plane = static_cast<uint32_t>(c) - m.plane;
                } else {
                    plane = 0;  // the CFA data is one plane
                }
                scale(row, col, m.at(v, double(col) / w, plane));
            }
        }
    };
    for (const DngGainMap& m : opcodes.gainMaps) applyMap(m, false);
    for (const DngGainMap& m : opcodes.rgbGainMaps) applyMap(m, true);
    for (const DngVignette& vig : opcodes.vignettes) {
        const double cy = vig.cy * h;
        const double cx = vig.cx * w;
        const double norm = farthestCorner(cy, cx, h, w);
        for (int row = 0; row < h; ++row) {
            const double dy = (row - cy) / norm;
            for (int col = 0; col < w; ++col) {
                const double dx = (col - cx) / norm;
                const double r2 = dx * dx + dy * dy;
                double gain = 1, power = 1;
                for (double k : vig.k) {
                    power *= r2;
                    gain += k * power;
                }
                scale(row, col, std::max(gain, 0.0));
            }
        }
    }
}

void applyWarps(const DngOpcodes& opcodes, uint16_t* pixels, int width, int height, int colors) {
    if (pixels == nullptr || width <= 0 || height <= 0 || (colors != 1 && colors != 3)) return;
    std::vector<uint16_t> source;
    for (const DngWarp& warp : opcodes.warps) {
        source.assign(pixels, pixels + size_t(width) * height * colors);
        const double cy = warp.cy * height;
        const double cx = warp.cx * width;
        const double norm = farthestCorner(cy, cx, height, width);
        auto sample = [&](double y, double x, int c) {
            x = std::clamp(x, 0.0, double(width - 1));
            y = std::clamp(y, 0.0, double(height - 1));
            const int x0 = std::min(static_cast<int>(x), width - 2 < 0 ? 0 : width - 2);
            const int y0 = std::min(static_cast<int>(y), height - 2 < 0 ? 0 : height - 2);
            const int x1 = std::min(x0 + 1, width - 1);
            const int y1 = std::min(y0 + 1, height - 1);
            const double fx = x - x0, fy = y - y0;
            auto at = [&](int yy, int xx) { return double(source[(size_t(yy) * width + xx) * colors + c]); };
            const double top = at(y0, x0) + (at(y0, x1) - at(y0, x0)) * fx;
            const double bottom = at(y1, x0) + (at(y1, x1) - at(y1, x0)) * fx;
            return static_cast<uint16_t>(std::clamp(std::lround(top + (bottom - top) * fy), 0l, 65535l));
        };
        for (int row = 0; row < height; ++row) {
            const double dy = (row - cy) / norm;
            uint16_t* out = pixels + size_t(row) * width * colors;
            for (int col = 0; col < width; ++col) {
                const double dx = (col - cx) / norm;
                const double r2 = dx * dx + dy * dy;
                for (int c = 0; c < colors; ++c) {
                    const DngWarp::Plane& p = warp.planes[std::min<size_t>(c, warp.planes.size() - 1)];
                    const double f = p.kr[0] + r2 * (p.kr[1] + r2 * (p.kr[2] + r2 * p.kr[3]));
                    const double tx = p.kt[0] * 2 * dx * dy + p.kt[1] * (r2 + 2 * dx * dx);
                    const double ty = p.kt[1] * 2 * dx * dy + p.kt[0] * (r2 + 2 * dy * dy);
                    out[col * colors + c] = sample(cy + (dy * f + ty) * norm, cx + (dx * f + tx) * norm, c);
                }
            }
        }
    }
}

}  // namespace photograin
