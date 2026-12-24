// SPDX-License-Identifier: GPL-3.0-or-later
#include "pano_stitch.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <functional>
#include <cmath>
#include <cstring>
#include <limits>
#include <numeric>
#include <random>
#include <thread>

namespace photograin {
namespace {

constexpr double PI = 3.14159265358979323846;

// ---- Threads and pixels ------------------------------------------------------------------------

/** Runs [body](begin, end) over [0, n) split across the CPU cores. */
template <typename F>
void parallelFor(int n, F body) {
    int threads = static_cast<int>(std::max(1u, std::min(8u, std::thread::hardware_concurrency())));
    if (n < 32 || threads == 1) {
        body(0, n);
        return;
    }
    std::vector<std::thread> pool;
    int chunk = (n + threads - 1) / threads;
    for (int t = 0; t < threads; ++t) {
        int begin = t * chunk;
        int end = std::min(n, begin + chunk);
        if (begin >= end) break;
        pool.emplace_back([=, &body] { body(begin, end); });
    }
    for (auto& th : pool) th.join();
}

const std::vector<float>& halfTable() {
    static const std::vector<float> table = [] {
        std::vector<float> t(65536);
        for (int h = 0; h < 65536; ++h) {
            int sign = (h >> 15) & 1;
            int exponent = (h >> 10) & 0x1F;
            int mantissa = h & 0x3FF;
            float v;
            if (exponent == 0) {
                v = std::ldexp(static_cast<float>(mantissa), -24);
            } else if (exponent == 31) {
                v = mantissa == 0 ? INFINITY : 0.0f;
            } else {
                v = std::ldexp(static_cast<float>(mantissa + 1024), exponent - 25);
            }
            t[h] = sign ? -v : v;
        }
        return t;
    }();
    return table;
}

/** Reads one pixel as RGB in 0..1. */
inline void readRgb(const PanoSource& s, int x, int y, float* rgb) {
    if (s.half) {
        const auto* p = reinterpret_cast<const uint16_t*>(static_cast<const uint8_t*>(s.pixels) +
                                                          static_cast<size_t>(y) * s.stride) + 4 * x;
        const float* table = halfTable().data();
        for (int c = 0; c < 3; ++c) rgb[c] = std::min(1.0f, std::max(0.0f, table[p[c]]));
    } else {
        const uint8_t* p = static_cast<const uint8_t*>(s.pixels) + static_cast<size_t>(y) * s.stride + 4 * x;
        for (int c = 0; c < 3; ++c) rgb[c] = p[c] * (1.0f / 255.0f);
    }
}

inline int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

struct Plane {
    int w = 0, h = 0;
    std::vector<float> v;
    Plane() = default;
    Plane(int w_, int h_, float fill = 0.0f) : w(w_), h(h_), v(static_cast<size_t>(w_) * h_, fill) {}
    float* row(int y) { return v.data() + static_cast<size_t>(y) * w; }
    const float* row(int y) const { return v.data() + static_cast<size_t>(y) * w; }
    float at(int x, int y) const { return v[static_cast<size_t>(y) * w + x]; }
};

/** Blurs with the 5-tap binomial kernel and keeps every other pixel. */
Plane reduce(const Plane& in) {
    static const float k[5] = {1 / 16.0f, 4 / 16.0f, 6 / 16.0f, 4 / 16.0f, 1 / 16.0f};
    int w2 = (in.w + 1) / 2, h2 = (in.h + 1) / 2;
    Plane tmp(w2, in.h);
    parallelFor(in.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* src = in.row(y);
            float* dst = tmp.row(y);
            for (int x = 0; x < w2; ++x) {
                float sum = 0;
                for (int i = -2; i <= 2; ++i) sum += k[i + 2] * src[clampi(2 * x + i, 0, in.w - 1)];
                dst[x] = sum;
            }
        }
    });
    Plane out(w2, h2);
    parallelFor(h2, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* r[5];
            for (int i = -2; i <= 2; ++i) r[i + 2] = tmp.row(clampi(2 * y + i, 0, in.h - 1));
            float* dst = out.row(y);
            for (int x = 0; x < w2; ++x) {
                float sum = 0;
                for (int i = 0; i < 5; ++i) sum += k[i] * r[i][x];
                dst[x] = sum;
            }
        }
    });
    return out;
}

/** The coarse plane's value expanded to fine pixel (x, y), interpolating between coarse samples. */
inline float expandAt(const Plane& coarse, int x, int y) {
    // Fine pixel x sits at coarse position x / 2.
    float fx = x * 0.5f, fy = y * 0.5f;
    int x0 = static_cast<int>(fx), y0 = static_cast<int>(fy);
    float ax = fx - x0, ay = fy - y0;
    int x1 = std::min(x0 + 1, coarse.w - 1), y1 = std::min(y0 + 1, coarse.h - 1);
    x0 = std::min(x0, coarse.w - 1);
    y0 = std::min(y0, coarse.h - 1);
    float top = coarse.at(x0, y0) * (1 - ax) + coarse.at(x1, y0) * ax;
    float bottom = coarse.at(x0, y1) * (1 - ax) + coarse.at(x1, y1) * ax;
    return top * (1 - ay) + bottom * ay;
}

/**
 * Fills the pixels of [planes] where [weight] is 0 with the colors around them, smoothly
 * (push-pull: averages up a pyramid of the known pixels, then brings them down into the gaps).
 */
void pushPullFill(std::vector<Plane*> planes, const Plane& weight) {
    if (weight.w <= 1 && weight.h <= 1) return;
    size_t n = planes.size();
    std::vector<Plane> coarse(n);
    for (size_t c = 0; c < n; ++c) {
        Plane premul(weight.w, weight.h);
        for (size_t i = 0; i < premul.v.size(); ++i) premul.v[i] = planes[c]->v[i] * weight.v[i];
        coarse[c] = reduce(premul);
    }
    Plane cw = reduce(weight);
    // Normalize the coarse level, then fill its own gaps recursively.
    std::vector<Plane*> cp(n);
    for (size_t c = 0; c < n; ++c) {
        for (size_t i = 0; i < cw.v.size(); ++i) coarse[c].v[i] = cw.v[i] > 1e-6f ? coarse[c].v[i] / cw.v[i] : 0.0f;
        cp[c] = &coarse[c];
    }
    Plane known(cw.w, cw.h);
    bool any = false, all = true;
    for (size_t i = 0; i < cw.v.size(); ++i) {
        known.v[i] = cw.v[i] > 1e-6f ? std::min(1.0f, cw.v[i] * 4.0f) : 0.0f;
        any |= known.v[i] > 0;
        all &= known.v[i] >= 1.0f;
    }
    if (!any) return;
    if (!all) pushPullFill(cp, known);
    for (int y = 0; y < weight.h; ++y) {
        for (int x = 0; x < weight.w; ++x) {
            float w = weight.at(x, y);
            if (w >= 1.0f) continue;
            size_t i = static_cast<size_t>(y) * weight.w + x;
            for (size_t c = 0; c < n; ++c) planes[c]->v[i] = planes[c]->v[i] * w + expandAt(coarse[c], x, y) * (1 - w);
        }
    }
}

// ---- Small linear algebra --------------------------------------------------------------------------

using Mat3 = std::array<double, 9>;
using Vec3 = std::array<double, 3>;

Mat3 identity() { return {1, 0, 0, 0, 1, 0, 0, 0, 1}; }

Mat3 mul(const Mat3& a, const Mat3& b) {
    Mat3 r{};
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 3; ++j) r[3 * i + j] = a[3 * i] * b[j] + a[3 * i + 1] * b[3 + j] + a[3 * i + 2] * b[6 + j];
    return r;
}

Mat3 transpose(const Mat3& a) { return {a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8]}; }

inline Vec3 apply(const Mat3& m, const Vec3& v) {
    return {m[0] * v[0] + m[1] * v[1] + m[2] * v[2], m[3] * v[0] + m[4] * v[1] + m[5] * v[2],
            m[6] * v[0] + m[7] * v[1] + m[8] * v[2]};
}

Vec3 cross(const Vec3& a, const Vec3& b) {
    return {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
}

double dot(const Vec3& a, const Vec3& b) { return a[0] * b[0] + a[1] * b[1] + a[2] * b[2]; }

double norm(const Vec3& a) { return std::sqrt(dot(a, a)); }

/** Rotation by the rotation vector [w] (axis times angle). */
Mat3 rodrigues(const Vec3& w) {
    double theta = norm(w);
    if (theta < 1e-12) return identity();
    double k[3] = {w[0] / theta, w[1] / theta, w[2] / theta};
    double c = std::cos(theta), s = std::sin(theta), t = 1 - c;
    return {t * k[0] * k[0] + c,        t * k[0] * k[1] - s * k[2], t * k[0] * k[2] + s * k[1],
            t * k[0] * k[1] + s * k[2], t * k[1] * k[1] + c,        t * k[1] * k[2] - s * k[0],
            t * k[0] * k[2] - s * k[1], t * k[1] * k[2] + s * k[0], t * k[2] * k[2] + c};
}

/** Eigenvalues (ascending) and eigenvectors (columns of [vectors]) of a symmetric n x n matrix. */
void symmetricEigen(std::vector<double> a, int n, std::vector<double>* values, std::vector<double>* vectors) {
    std::vector<double> v(n * n, 0.0);
    for (int i = 0; i < n; ++i) v[i * n + i] = 1;
    for (int sweep = 0; sweep < 60; ++sweep) {
        double off = 0;
        for (int p = 0; p < n; ++p)
            for (int q = p + 1; q < n; ++q) off += a[p * n + q] * a[p * n + q];
        if (off < 1e-24) break;
        for (int p = 0; p < n; ++p) {
            for (int q = p + 1; q < n; ++q) {
                double apq = a[p * n + q];
                if (std::fabs(apq) < 1e-300) continue;
                double theta = (a[q * n + q] - a[p * n + p]) / (2 * apq);
                double t = (theta >= 0 ? 1 : -1) / (std::fabs(theta) + std::sqrt(theta * theta + 1));
                double c = 1 / std::sqrt(t * t + 1), s = t * c;
                for (int k = 0; k < n; ++k) {
                    double akp = a[k * n + p], akq = a[k * n + q];
                    a[k * n + p] = c * akp - s * akq;
                    a[k * n + q] = s * akp + c * akq;
                }
                for (int k = 0; k < n; ++k) {
                    double apk = a[p * n + k], aqk = a[q * n + k];
                    a[p * n + k] = c * apk - s * aqk;
                    a[q * n + k] = s * apk + c * aqk;
                }
                for (int k = 0; k < n; ++k) {
                    double vkp = v[k * n + p], vkq = v[k * n + q];
                    v[k * n + p] = c * vkp - s * vkq;
                    v[k * n + q] = s * vkp + c * vkq;
                }
            }
        }
    }
    std::vector<int> order(n);
    std::iota(order.begin(), order.end(), 0);
    std::sort(order.begin(), order.end(), [&](int x, int y) { return a[x * n + x] < a[y * n + y]; });
    values->assign(n, 0);
    vectors->assign(n * n, 0);
    for (int j = 0; j < n; ++j) {
        (*values)[j] = a[order[j] * n + order[j]];
        for (int k = 0; k < n; ++k) (*vectors)[k * n + j] = v[k * n + order[j]];
    }
}

/** Solves the n x n system [a] x = [b] by Gaussian elimination with partial pivoting. */
bool solveLinear(std::vector<double> a, std::vector<double> b, int n, std::vector<double>* x) {
    for (int col = 0; col < n; ++col) {
        int pivot = col;
        for (int r = col + 1; r < n; ++r)
            if (std::fabs(a[r * n + col]) > std::fabs(a[pivot * n + col])) pivot = r;
        if (std::fabs(a[pivot * n + col]) < 1e-14) return false;
        if (pivot != col) {
            for (int k = 0; k < n; ++k) std::swap(a[col * n + k], a[pivot * n + k]);
            std::swap(b[col], b[pivot]);
        }
        for (int r = col + 1; r < n; ++r) {
            double f = a[r * n + col] / a[col * n + col];
            if (f == 0) continue;
            for (int k = col; k < n; ++k) a[r * n + k] -= f * a[col * n + k];
            b[r] -= f * b[col];
        }
    }
    x->assign(n, 0);
    for (int r = n - 1; r >= 0; --r) {
        double s = b[r];
        for (int k = r + 1; k < n; ++k) s -= a[r * n + k] * (*x)[k];
        (*x)[r] = s / a[r * n + r];
    }
    return true;
}

// ---- Features ------------------------------------------------------------------------------------

/** Longest side of the gray image the features are found in. */
constexpr int FEATURE_EDGE = 1024;
/** Longest side of the color thumbnails the exposures are compared on. */
constexpr int GAIN_EDGE = 320;
constexpr int PATCH_RADIUS = 15;
constexpr int GRID_X = 14, GRID_Y = 10, PER_CELL = 8;

struct Feature {
    /** Centered, in units of the shot's width. */
    double x = 0, y = 0;
    uint64_t bits[4] = {};
};

struct Thumb {
    int w = 0, h = 0;
    std::vector<float> rgb;  // interleaved
};

struct ShotData {
    std::vector<Feature> features;
    Thumb thumb;
    /** Size of one feature-image pixel in units of the shot's width. */
    double unit = 0;
};

/** Area average of [s] into a [factor] times smaller gray plane. */
Plane grayOf(const PanoSource& s, int factor) {
    int w = std::max(1, s.width / factor), h = std::max(1, s.height / factor);
    Plane g(w, h);
    parallelFor(h, [&](int y0, int y1) {
        float rgb[3];
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < w; ++x) {
                float sum = 0;
                for (int j = 0; j < factor; ++j) {
                    for (int i = 0; i < factor; ++i) {
                        readRgb(s, std::min(s.width - 1, x * factor + i), std::min(s.height - 1, y * factor + j), rgb);
                        sum += 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
                    }
                }
                g.row(y)[x] = sum / (factor * factor);
            }
        }
    });
    return g;
}

Thumb thumbOf(const PanoSource& s) {
    int factor = std::max(1, (std::max(s.width, s.height) + GAIN_EDGE - 1) / GAIN_EDGE);
    Thumb t;
    t.w = std::max(1, s.width / factor);
    t.h = std::max(1, s.height / factor);
    t.rgb.assign(static_cast<size_t>(t.w) * t.h * 3, 0.0f);
    parallelFor(t.h, [&](int y0, int y1) {
        float rgb[3];
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < t.w; ++x) {
                float sum[3] = {0, 0, 0};
                for (int j = 0; j < factor; ++j) {
                    for (int i = 0; i < factor; ++i) {
                        readRgb(s, std::min(s.width - 1, x * factor + i), std::min(s.height - 1, y * factor + j), rgb);
                        for (int c = 0; c < 3; ++c) sum[c] += rgb[c];
                    }
                }
                for (int c = 0; c < 3; ++c) t.rgb[(static_cast<size_t>(y) * t.w + x) * 3 + c] = sum[c] / (factor * factor);
            }
        }
    });
    return t;
}

/** Separable Gaussian blur. */
Plane blur(const Plane& in, float sigma) {
    int r = std::max(1, static_cast<int>(std::ceil(sigma * 3)));
    std::vector<float> k(2 * r + 1);
    float sum = 0;
    for (int i = -r; i <= r; ++i) sum += k[i + r] = std::exp(-0.5f * i * i / (sigma * sigma));
    for (float& v : k) v /= sum;
    Plane tmp(in.w, in.h), out(in.w, in.h);
    parallelFor(in.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            const float* src = in.row(y);
            float* dst = tmp.row(y);
            for (int x = 0; x < in.w; ++x) {
                float s = 0;
                for (int i = -r; i <= r; ++i) s += k[i + r] * src[clampi(x + i, 0, in.w - 1)];
                dst[x] = s;
            }
        }
    });
    parallelFor(in.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            float* dst = out.row(y);
            for (int x = 0; x < in.w; ++x) {
                float s = 0;
                for (int i = -r; i <= r; ++i) s += k[i + r] * tmp.at(x, clampi(y + i, 0, in.h - 1));
                dst[x] = s;
            }
        }
    });
    return out;
}

/** 256 point pairs inside the patch, Gaussian around its center, the same on every run. */
const std::vector<std::array<int8_t, 4>>& briefPattern() {
    static const std::vector<std::array<int8_t, 4>> pattern = [] {
        std::mt19937 rng(20071118u);
        std::normal_distribution<double> gauss(0.0, (2 * PATCH_RADIUS + 1) / 5.0);
        std::vector<std::array<int8_t, 4>> p;
        while (p.size() < 256) {
            std::array<int, 4> v{};
            for (int& c : v) c = static_cast<int>(std::lround(gauss(rng)));
            if (v[0] * v[0] + v[1] * v[1] > PATCH_RADIUS * PATCH_RADIUS) continue;
            if (v[2] * v[2] + v[3] * v[3] > PATCH_RADIUS * PATCH_RADIUS) continue;
            if (v[0] == v[2] && v[1] == v[3]) continue;
            p.push_back({static_cast<int8_t>(v[0]), static_cast<int8_t>(v[1]), static_cast<int8_t>(v[2]),
                         static_cast<int8_t>(v[3])});
        }
        return p;
    }();
    return pattern;
}

/**
 * Harris corners spread over a grid, each with an oriented binary descriptor (oriented BRIEF, as
 * in ORB), so shots can be matched even if the camera was tilted a little between them.
 */
ShotData analyze(const PanoSource& s) {
    ShotData data;
    int factor = std::max(1, (std::max(s.width, s.height) + FEATURE_EDGE - 1) / FEATURE_EDGE);
    data.unit = static_cast<double>(factor) / s.width;
    data.thumb = thumbOf(s);
    Plane gray = grayOf(s, factor);
    // Gamma-encoded values make dark areas count as much as bright ones.
    Plane smooth = blur(gray, 1.0f);
    Plane patch = blur(gray, 2.0f);
    int w = gray.w, h = gray.h;

    Plane xx(w, h), yy(w, h), xy(w, h);
    parallelFor(h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < w; ++x) {
                float gx = 0.5f * (smooth.at(std::min(x + 1, w - 1), y) - smooth.at(std::max(x - 1, 0), y));
                float gy = 0.5f * (smooth.at(x, std::min(y + 1, h - 1)) - smooth.at(x, std::max(y - 1, 0)));
                size_t i = static_cast<size_t>(y) * w + x;
                xx.v[i] = gx * gx;
                yy.v[i] = gy * gy;
                xy.v[i] = gx * gy;
            }
        }
    });
    xx = blur(xx, 1.5f);
    yy = blur(yy, 1.5f);
    xy = blur(xy, 1.5f);
    Plane response(w, h);
    for (size_t i = 0; i < response.v.size(); ++i) {
        float det = xx.v[i] * yy.v[i] - xy.v[i] * xy.v[i];
        float tr = xx.v[i] + yy.v[i];
        response.v[i] = det - 0.04f * tr * tr;
    }

    int margin = PATCH_RADIUS + 2;
    struct Corner { float r; int x, y; };
    std::vector<std::vector<Corner>> cells(GRID_X * GRID_Y);
    for (int y = margin; y < h - margin; ++y) {
        for (int x = margin; x < w - margin; ++x) {
            float r = response.at(x, y);
            // Flat sky and noise stay below this: about a 2% step in brightness.
            if (r < 1e-9f) continue;
            bool peak = true;
            for (int j = -2; j <= 2 && peak; ++j)
                for (int i = -2; i <= 2; ++i)
                    if ((i || j) && response.at(x + i, y + j) >= r) { peak = false; break; }
            if (!peak) continue;
            int cell = std::min(GRID_Y - 1, y * GRID_Y / h) * GRID_X + std::min(GRID_X - 1, x * GRID_X / w);
            cells[cell].push_back({r, x, y});
        }
    }

    const auto& pattern = briefPattern();
    for (auto& cell : cells) {
        std::sort(cell.begin(), cell.end(), [](const Corner& a, const Corner& b) { return a.r > b.r; });
        if (cell.size() > PER_CELL) cell.resize(PER_CELL);
        for (const Corner& c : cell) {
            // Orientation from the intensity centroid of the patch.
            double m10 = 0, m01 = 0;
            for (int j = -PATCH_RADIUS; j <= PATCH_RADIUS; ++j) {
                for (int i = -PATCH_RADIUS; i <= PATCH_RADIUS; ++i) {
                    if (i * i + j * j > PATCH_RADIUS * PATCH_RADIUS) continue;
                    float v = patch.at(c.x + i, c.y + j);
                    m10 += i * v;
                    m01 += j * v;
                }
            }
            double angle = std::atan2(m01, m10);
            double ca = std::cos(angle), sa = std::sin(angle);
            Feature f;
            for (size_t k = 0; k < pattern.size(); ++k) {
                const auto& p = pattern[k];
                int ax = clampi(c.x + static_cast<int>(std::lround(ca * p[0] - sa * p[1])), 0, w - 1);
                int ay = clampi(c.y + static_cast<int>(std::lround(sa * p[0] + ca * p[1])), 0, h - 1);
                int bx = clampi(c.x + static_cast<int>(std::lround(ca * p[2] - sa * p[3])), 0, w - 1);
                int by = clampi(c.y + static_cast<int>(std::lround(sa * p[2] + ca * p[3])), 0, h - 1);
                if (patch.at(ax, ay) < patch.at(bx, by)) f.bits[k >> 6] |= uint64_t{1} << (k & 63);
            }
            f.x = ((c.x + 0.5) * factor - s.width / 2.0) / s.width;
            f.y = ((c.y + 0.5) * factor - s.height / 2.0) / s.width;
            data.features.push_back(f);
        }
    }
    return data;
}

inline int hamming(const Feature& a, const Feature& b) {
    return __builtin_popcountll(a.bits[0] ^ b.bits[0]) + __builtin_popcountll(a.bits[1] ^ b.bits[1]) +
           __builtin_popcountll(a.bits[2] ^ b.bits[2]) + __builtin_popcountll(a.bits[3] ^ b.bits[3]);
}

struct Match { double ax, ay, bx, by; };

/** Mutual nearest neighbours that pass the ratio test. */
std::vector<Match> matchFeatures(const std::vector<Feature>& a, const std::vector<Feature>& b) {
    std::vector<Match> out;
    if (a.empty() || b.empty()) return out;
    std::vector<int> bestA(a.size(), -1), bestB(b.size(), -1), distB(b.size(), 1 << 20);
    std::vector<int> secondA(a.size(), 1 << 20), distA(a.size(), 1 << 20);
    for (size_t i = 0; i < a.size(); ++i) {
        for (size_t j = 0; j < b.size(); ++j) {
            int d = hamming(a[i], b[j]);
            if (d < distA[i]) {
                secondA[i] = distA[i];
                distA[i] = d;
                bestA[i] = static_cast<int>(j);
            } else if (d < secondA[i]) {
                secondA[i] = d;
            }
            if (d < distB[j]) {
                distB[j] = d;
                bestB[j] = static_cast<int>(i);
            }
        }
    }
    for (size_t i = 0; i < a.size(); ++i) {
        int j = bestA[i];
        if (j < 0 || bestB[j] != static_cast<int>(i)) continue;
        if (distA[i] > 70 || distA[i] >= 0.8 * secondA[i]) continue;
        out.push_back({a[i].x, a[i].y, b[j].x, b[j].y});
    }
    return out;
}

// ---- Homographies --------------------------------------------------------------------------------

/** Least squares homography taking b to a, with h[8] = 1. */
bool fitHomography(const std::vector<Match>& m, const std::vector<int>& use, double h[9]) {
    std::vector<double> ata(64, 0.0), atb(8, 0.0);
    auto add = [&](const double row[8], double rhs) {
        for (int i = 0; i < 8; ++i) {
            atb[i] += row[i] * rhs;
            for (int j = 0; j < 8; ++j) ata[i * 8 + j] += row[i] * row[j];
        }
    };
    for (int k : use) {
        const Match& p = m[k];
        double r1[8] = {p.bx, p.by, 1, 0, 0, 0, -p.ax * p.bx, -p.ax * p.by};
        double r2[8] = {0, 0, 0, p.bx, p.by, 1, -p.ay * p.bx, -p.ay * p.by};
        add(r1, p.ax);
        add(r2, p.ay);
    }
    std::vector<double> x;
    if (!solveLinear(ata, atb, 8, &x)) return false;
    for (int i = 0; i < 8; ++i) h[i] = x[i];
    h[8] = 1;
    return std::isfinite(h[0]);
}

inline double transferError(const double h[9], const Match& p) {
    double w = h[6] * p.bx + h[7] * p.by + h[8];
    if (std::fabs(w) < 1e-9) return 1e9;
    double x = (h[0] * p.bx + h[1] * p.by + h[2]) / w, y = (h[3] * p.bx + h[4] * p.by + h[5]) / w;
    return std::hypot(x - p.ax, y - p.ay);
}

/** RANSAC homography; returns the inliers' indices. */
std::vector<int> ransacHomography(const std::vector<Match>& m, double threshold, double h[9], uint32_t seed) {
    std::vector<int> best;
    if (m.size() < 6) return best;
    std::mt19937 rng(seed);
    std::uniform_int_distribution<int> pick(0, static_cast<int>(m.size()) - 1);
    int iterations = 800;
    for (int it = 0; it < iterations; ++it) {
        std::vector<int> sample;
        while (sample.size() < 4) {
            int k = pick(rng);
            if (std::find(sample.begin(), sample.end(), k) == sample.end()) sample.push_back(k);
        }
        double cand[9];
        if (!fitHomography(m, sample, cand)) continue;
        std::vector<int> inliers;
        for (size_t k = 0; k < m.size(); ++k)
            if (transferError(cand, m[k]) < threshold) inliers.push_back(static_cast<int>(k));
        if (inliers.size() > best.size()) {
            best = std::move(inliers);
            double ratio = static_cast<double>(best.size()) / m.size();
            double fail = 1 - std::pow(ratio, 4);
            if (fail < 1e-9) break;
            iterations = std::min(iterations, static_cast<int>(std::ceil(std::log(0.001) / std::log(fail))) + 1);
        }
    }
    if (best.size() < 4) return {};
    // Refit on every inlier, twice, as the set settles.
    for (int pass = 0; pass < 2; ++pass) {
        if (!fitHomography(m, best, h)) return {};
        std::vector<int> inliers;
        for (size_t k = 0; k < m.size(); ++k)
            if (transferError(h, m[k]) < threshold) inliers.push_back(static_cast<int>(k));
        if (inliers.size() < 4) return {};
        best = std::move(inliers);
    }
    return best;
}

/**
 * The focal length (units of the image's width, centered coordinates) that makes [h] a pure
 * rotation, after Szeliski and Shum; 0 if it cannot tell.
 */
double focalFromHomography(const double h[9]) {
    double f0 = 0, f1 = 0;
    bool ok0 = true, ok1 = true;
    double d1 = h[6] * h[7];
    double d2 = (h[7] - h[6]) * (h[7] + h[6]);
    double v1 = -(h[0] * h[1] + h[3] * h[4]) / d1;
    double v2 = (h[0] * h[0] + h[3] * h[3] - h[1] * h[1] - h[4] * h[4]) / d2;
    if (v1 < v2) std::swap(v1, v2);
    if (v1 > 0 && v2 > 0) f1 = std::sqrt(std::fabs(d1) > std::fabs(d2) ? v1 : v2);
    else if (v1 > 0) f1 = std::sqrt(v1);
    else ok1 = false;
    d1 = h[0] * h[3] + h[1] * h[4];
    d2 = h[0] * h[0] + h[1] * h[1] - h[3] * h[3] - h[4] * h[4];
    v1 = -h[2] * h[5] / d1;
    v2 = (h[5] * h[5] - h[2] * h[2]) / d2;
    if (v1 < v2) std::swap(v1, v2);
    if (v1 > 0 && v2 > 0) f0 = std::sqrt(std::fabs(d1) > std::fabs(d2) ? v1 : v2);
    else if (v1 > 0) f0 = std::sqrt(v1);
    else ok0 = false;
    if (!ok0 || !ok1 || !std::isfinite(f0) || !std::isfinite(f1)) return 0;
    return std::sqrt(f0 * f1);
}

/** The rotation R with a ~ R b for the paired unit rays (Horn's quaternion method). */
Mat3 rotationBetween(const std::vector<Vec3>& a, const std::vector<Vec3>& b) {
    double s[3][3] = {};
    for (size_t k = 0; k < a.size(); ++k)
        for (int i = 0; i < 3; ++i)
            for (int j = 0; j < 3; ++j) s[i][j] += b[k][i] * a[k][j];
    double sxx = s[0][0], sxy = s[0][1], sxz = s[0][2], syx = s[1][0], syy = s[1][1], syz = s[1][2];
    double szx = s[2][0], szy = s[2][1], szz = s[2][2];
    std::vector<double> n = {
        sxx + syy + szz, syz - szy,        szx - sxz,         sxy - syx,
        syz - szy,       sxx - syy - szz,  sxy + syx,         szx + sxz,
        szx - sxz,       sxy + syx,        -sxx + syy - szz,  syz + szy,
        sxy - syx,       szx + sxz,        syz + szy,         -sxx - syy + szz};
    std::vector<double> values, vectors;
    symmetricEigen(n, 4, &values, &vectors);
    double q0 = vectors[0 * 4 + 3], qx = vectors[1 * 4 + 3], qy = vectors[2 * 4 + 3], qz = vectors[3 * 4 + 3];
    return {q0 * q0 + qx * qx - qy * qy - qz * qz, 2 * (qx * qy - q0 * qz),                 2 * (qx * qz + q0 * qy),
            2 * (qy * qx + q0 * qz),                 q0 * q0 - qx * qx + qy * qy - qz * qz, 2 * (qy * qz - q0 * qx),
            2 * (qz * qx - q0 * qy),                 2 * (qz * qy + q0 * qx),                 q0 * q0 - qx * qx - qy * qy + qz * qz};
}

// ---- Bundle adjustment ---------------------------------------------------------------------------

struct PairMatches {
    int i = 0, j = 0;
    /** Inlier matches: a in shot i, b in shot j. */
    std::vector<Match> m;
};

/** Where the ray of point (x, y) in shot j lands in shot i, given R_i R_j^T. */
inline bool transfer(const Mat3& rij, double f, double x, double y, double* ox, double* oy) {
    Vec3 r = apply(rij, {x, y, f});
    if (r[2] <= 1e-6) return false;
    *ox = f * r[0] / r[2];
    *oy = f * r[1] / r[2];
    return true;
}

/** Residuals of one pair, both ways, scaled by [weights] (one per match). */
void pairResiduals(const PairMatches& p, const Mat3& ri, const Mat3& rj, double f, const std::vector<double>& weights,
                   double* out) {
    Mat3 rij = mul(ri, transpose(rj));
    Mat3 rji = transpose(rij);
    for (size_t k = 0; k < p.m.size(); ++k) {
        const Match& m = p.m[k];
        double w = weights[k];
        double x, y;
        if (transfer(rij, f, m.bx, m.by, &x, &y)) {
            out[4 * k] = w * (x - m.ax);
            out[4 * k + 1] = w * (y - m.ay);
        } else {
            out[4 * k] = out[4 * k + 1] = w;
        }
        if (transfer(rji, f, m.ax, m.ay, &x, &y)) {
            out[4 * k + 2] = w * (x - m.bx);
            out[4 * k + 3] = w * (y - m.by);
        } else {
            out[4 * k + 2] = out[4 * k + 3] = w;
        }
    }
}

struct BundleState {
    std::vector<Mat3> rotations;
    double focal = 0;
};

/**
 * Refines every rotation and the shared focal length to bring matched points together
 * (Levenberg-Marquardt, Huber weights). [cameraIndex] maps a shot to its parameter block
 * (-1 for the fixed reference and unused shots).
 */
double bundleAdjust(const std::vector<PairMatches>& pairs, const std::vector<int>& cameraIndex, int blocks,
                    double focalPrior, double priorSpread, double huber, BundleState* state, const PanoProgress& progress) {
    int params = 3 * blocks + 1;
    size_t residualCount = 0;
    for (const auto& p : pairs) residualCount += 4 * p.m.size();
    if (residualCount == 0) return 0;
    double priorWeight = std::sqrt(static_cast<double>(residualCount)) * huber / std::max(1e-6, priorSpread * focalPrior);

    std::vector<std::vector<double>> weights(pairs.size());
    for (size_t k = 0; k < pairs.size(); ++k) weights[k].assign(pairs[k].m.size(), 1.0);

    auto cost = [&](const BundleState& s) {
        double total = 0;
        std::vector<double> r;
        for (size_t k = 0; k < pairs.size(); ++k) {
            const auto& p = pairs[k];
            r.resize(4 * p.m.size());
            pairResiduals(p, s.rotations[p.i], s.rotations[p.j], s.focal, weights[k], r.data());
            for (double v : r) total += v * v;
        }
        double pr = priorWeight * (s.focal - focalPrior);
        return total + pr * pr;
    };

    auto updateWeights = [&](const BundleState& s) {
        for (size_t k = 0; k < pairs.size(); ++k) {
            const auto& p = pairs[k];
            Mat3 rij = mul(s.rotations[p.i], transpose(s.rotations[p.j]));
            Mat3 rji = transpose(rij);
            for (size_t n = 0; n < p.m.size(); ++n) {
                const Match& m = p.m[n];
                double x, y, e = 0;
                if (transfer(rij, s.focal, m.bx, m.by, &x, &y)) e = std::max(e, std::hypot(x - m.ax, y - m.ay));
                else e = 1;
                if (transfer(rji, s.focal, m.ax, m.ay, &x, &y)) e = std::max(e, std::hypot(x - m.bx, y - m.by));
                else e = 1;
                weights[k][n] = e <= huber ? 1.0 : std::sqrt(huber / e);
            }
        }
    };

    double lambda = 1e-3;
    updateWeights(*state);
    double current = cost(*state);
    for (int iteration = 0; iteration < 60; ++iteration) {
        if (progress && !progress(iteration / 60.0f)) return -1;
        std::vector<double> jtj(params * params, 0.0), jtr(params, 0.0);
        std::vector<double> r0, r1;
        for (size_t k = 0; k < pairs.size(); ++k) {
            const auto& p = pairs[k];
            size_t n = 4 * p.m.size();
            r0.resize(n);
            pairResiduals(p, state->rotations[p.i], state->rotations[p.j], state->focal, weights[k], r0.data());
            // Numeric derivatives in the 7 parameters this pair depends on.
            int idx[7];
            std::vector<std::vector<double>> cols(7);
            int count = 0;
            for (int side = 0; side < 2; ++side) {
                int cam = side == 0 ? p.i : p.j;
                int block = cameraIndex[cam];
                if (block < 0) continue;
                for (int a = 0; a < 3; ++a) {
                    const double eps = 1e-6;
                    Vec3 d{0, 0, 0};
                    d[a] = eps;
                    Mat3 ri = state->rotations[p.i], rj = state->rotations[p.j];
                    if (side == 0) ri = mul(rodrigues(d), ri);
                    else rj = mul(rodrigues(d), rj);
                    r1.resize(n);
                    pairResiduals(p, ri, rj, state->focal, weights[k], r1.data());
                    cols[count].resize(n);
                    for (size_t q = 0; q < n; ++q) cols[count][q] = (r1[q] - r0[q]) / eps;
                    idx[count++] = 3 * block + a;
                }
            }
            {
                double eps = 1e-7 * state->focal;
                r1.resize(n);
                pairResiduals(p, state->rotations[p.i], state->rotations[p.j], state->focal + eps, weights[k], r1.data());
                cols[count].resize(n);
                for (size_t q = 0; q < n; ++q) cols[count][q] = (r1[q] - r0[q]) / eps;
                idx[count++] = params - 1;
            }
            for (int a = 0; a < count; ++a) {
                double g = 0;
                for (size_t q = 0; q < n; ++q) g += cols[a][q] * r0[q];
                jtr[idx[a]] += g;
                for (int b = a; b < count; ++b) {
                    double s = 0;
                    for (size_t q = 0; q < n; ++q) s += cols[a][q] * cols[b][q];
                    jtj[idx[a] * params + idx[b]] += s;
                    if (b != a) jtj[idx[b] * params + idx[a]] += s;
                }
            }
        }
        double pr = priorWeight * (state->focal - focalPrior);
        jtj[(params - 1) * params + params - 1] += priorWeight * priorWeight;
        jtr[params - 1] += priorWeight * pr;

        bool improved = false;
        for (int attempt = 0; attempt < 8 && !improved; ++attempt) {
            std::vector<double> a = jtj, b(params);
            for (int i = 0; i < params; ++i) {
                a[i * params + i] += lambda * std::max(1e-12, jtj[i * params + i]);
                b[i] = -jtr[i];
            }
            std::vector<double> step;
            if (!solveLinear(a, b, params, &step)) {
                lambda *= 10;
                continue;
            }
            BundleState next = *state;
            for (size_t cam = 0; cam < cameraIndex.size(); ++cam) {
                int block = cameraIndex[cam];
                if (block < 0) continue;
                next.rotations[cam] = mul(rodrigues({step[3 * block], step[3 * block + 1], step[3 * block + 2]}),
                                          next.rotations[cam]);
            }
            next.focal = std::max(0.05, state->focal + step[params - 1]);
            double c = cost(next);
            if (c < current) {
                double gain = (current - c) / std::max(1e-30, current);
                *state = next;
                current = c;
                lambda = std::max(1e-9, lambda / 3);
                improved = true;
                if (gain < 1e-7) iteration = 1000;  // converged
            } else {
                lambda *= 5;
            }
        }
        if (!improved) break;
        updateWeights(*state);
        current = cost(*state);
    }
    // Plain RMS of the unweighted residuals.
    double sum = 0;
    std::vector<double> r;
    for (const auto& p : pairs) {
        std::vector<double> ones(p.m.size(), 1.0);
        r.resize(4 * p.m.size());
        pairResiduals(p, state->rotations[p.i], state->rotations[p.j], state->focal, ones, r.data());
        for (double v : r) sum += v * v;
    }
    return std::sqrt(sum / residualCount);
}

/** RMS distance between the matched points of one pair under the current rotations. */
double pairError(const PairMatches& p, const BundleState& s) {
    std::vector<double> ones(p.m.size(), 1.0), r(4 * p.m.size());
    pairResiduals(p, s.rotations[p.i], s.rotations[p.j], s.focal, ones, r.data());
    double sum = 0;
    for (double v : r) sum += v * v;
    return std::sqrt(sum / std::max<size_t>(1, r.size()));
}

/**
 * Turns the panorama so its horizon is level: "up" becomes the direction every shot's
 * horizontal axis is perpendicular to, and "ahead" the average direction the shots face.
 */
void levelHorizon(std::vector<Mat3>* rotations, const std::vector<bool>& used, int reference) {
    std::vector<double> c(9, 0.0);
    Vec3 down{0, 0, 0}, ahead{0, 0, 0};
    for (size_t i = 0; i < rotations->size(); ++i) {
        if (!used[i]) continue;
        const Mat3& r = (*rotations)[i];
        Vec3 x{r[0], r[1], r[2]};
        for (int a = 0; a < 3; ++a)
            for (int b = 0; b < 3; ++b) c[a * 3 + b] += x[a] * x[b];
        for (int a = 0; a < 3; ++a) {
            down[a] += r[3 + a];
            ahead[a] += r[6 + a];
        }
    }
    std::vector<double> values, vectors;
    symmetricEigen(c, 3, &values, &vectors);
    Vec3 y;
    if (values[1] > 1e-3 * std::max(1e-12, values[2])) {
        y = {vectors[0], vectors[3], vectors[6]};
        if (dot(y, down) < 0) y = {-y[0], -y[1], -y[2]};
    } else {
        // Every shot has the same horizontal axis (a vertical sweep): keep the shots' own "down".
        double n = norm(down);
        if (n < 1e-9) return;
        y = {down[0] / n, down[1] / n, down[2] / n};
    }
    Vec3 z{ahead[0] - dot(ahead, y) * y[0], ahead[1] - dot(ahead, y) * y[1], ahead[2] - dot(ahead, y) * y[2]};
    if (norm(z) < 1e-3) {
        // A full circle faces nowhere on average: look where the reference shot does.
        const Mat3& r = (*rotations)[reference];
        Vec3 f{r[6], r[7], r[8]};
        z = {f[0] - dot(f, y) * y[0], f[1] - dot(f, y) * y[1], f[2] - dot(f, y) * y[2]};
        if (norm(z) < 1e-6) return;
    }
    double nz = norm(z);
    z = {z[0] / nz, z[1] / nz, z[2] / nz};
    Vec3 x = cross(y, z);
    Mat3 world{x[0], x[1], x[2], y[0], y[1], y[2], z[0], z[1], z[2]};
    Mat3 back = transpose(world);
    for (size_t i = 0; i < rotations->size(); ++i) (*rotations)[i] = mul((*rotations)[i], back);
}

// ---- Exposure ------------------------------------------------------------------------------------

/** Bilinear sample of a thumbnail at continuous pixel coordinates. */
inline bool sampleThumb(const Thumb& t, double px, double py, float* rgb) {
    double fx = px - 0.5, fy = py - 0.5;
    if (fx < 0 || fy < 0 || fx > t.w - 1 || fy > t.h - 1) return false;
    int x0 = static_cast<int>(fx), y0 = static_cast<int>(fy);
    int x1 = std::min(x0 + 1, t.w - 1), y1 = std::min(y0 + 1, t.h - 1);
    float ax = static_cast<float>(fx - x0), ay = static_cast<float>(fy - y0);
    for (int c = 0; c < 3; ++c) {
        float a = t.rgb[(static_cast<size_t>(y0) * t.w + x0) * 3 + c], b = t.rgb[(static_cast<size_t>(y0) * t.w + x1) * 3 + c];
        float d = t.rgb[(static_cast<size_t>(y1) * t.w + x0) * 3 + c], e = t.rgb[(static_cast<size_t>(y1) * t.w + x1) * 3 + c];
        rgb[c] = (a * (1 - ax) + b * ax) * (1 - ay) + (d * (1 - ax) + e * ax) * ay;
    }
    return true;
}

/**
 * Per-shot gains that make the overlaps match in brightness and color (Brown and Lowe's gain
 * compensation), so seams do not show when the camera changed its exposure between shots.
 */
void compensateGains(const std::vector<ShotData>& shots, const BundleState& s, const std::vector<bool>& used,
                     double aspect, std::vector<PanoCamera>* cameras) {
    size_t n = shots.size();
    // A weak pull towards 1: the overlaps decide, the prior only keeps the overall exposure.
    const double sigmaN = 10.0 / 255, sigmaG = 0.3;
    std::vector<double> count(n * n, 0.0), mean(n * n * 3, 0.0);
    for (size_t i = 0; i < n; ++i) {
        if (!used[i]) continue;
        const Thumb& ti = shots[i].thumb;
        for (size_t j = 0; j < n; ++j) {
            if (j == i || !used[j]) continue;
            const Thumb& tj = shots[j].thumb;
            Mat3 rji = mul(s.rotations[j], transpose(s.rotations[i]));
            double sumI[3] = {0, 0, 0};
            double nIJ = 0;
            for (int y = 0; y < ti.h; y += 2) {
                for (int x = 0; x < ti.w; x += 2) {
                    double cx = (x + 0.5) / ti.w - 0.5, cy = ((y + 0.5) / ti.h - 0.5) / aspect;
                    double ox, oy;
                    if (!transfer(rji, s.focal, cx, cy, &ox, &oy)) continue;
                    float a[3], b[3];
                    const float* pa = &ti.rgb[(static_cast<size_t>(y) * ti.w + x) * 3];
                    std::copy(pa, pa + 3, a);
                    if (!sampleThumb(tj, (ox + 0.5) * tj.w, (oy * aspect + 0.5) * tj.h, b)) continue;
                    bool clipped = false;
                    for (int c = 0; c < 3; ++c) clipped |= a[c] > 0.97f || b[c] > 0.97f || a[c] < 0.02f || b[c] < 0.02f;
                    if (clipped) continue;
                    for (int c = 0; c < 3; ++c) sumI[c] += a[c];
                    nIJ += 1;
                }
            }
            if (nIJ < 20) continue;
            count[i * n + j] = nIJ;
            // The mean of shot i where shot j overlaps it; the loop over j gives the other side.
            for (int c = 0; c < 3; ++c) mean[(i * n + j) * 3 + c] = sumI[c] / nIJ;
        }
    }
    for (int c = 0; c < 3; ++c) {
        std::vector<double> a(n * n, 0.0), b(n, 0.0);
        for (size_t i = 0; i < n; ++i) {
            a[i * n + i] = 1;  // unused shots keep gain 1
            if (!used[i]) continue;
            a[i * n + i] = 0;
            bool any = false;
            for (size_t j = 0; j < n; ++j) {
                if (j == i) continue;
                double nij = std::min(count[i * n + j], count[j * n + i]);
                if (nij <= 0) continue;
                any = true;
                double iij = mean[(i * n + j) * 3 + c], iji = mean[(j * n + i) * 3 + c];
                a[i * n + i] += nij * (2 * iij * iij / (sigmaN * sigmaN) + 1 / (sigmaG * sigmaG));
                a[i * n + j] -= nij * 2 * iij * iji / (sigmaN * sigmaN);
                b[i] += nij / (sigmaG * sigmaG);
            }
            if (!any) {
                a[i * n + i] = 1;
                b[i] = 1;
            }
        }
        for (size_t i = 0; i < n; ++i)
            if (!used[i]) b[i] = 1;
        std::vector<double> g;
        if (!solveLinear(a, b, static_cast<int>(n), &g)) continue;
        for (size_t i = 0; i < n; ++i)
            (*cameras)[i].gain[c] = static_cast<float>(std::min(2.0, std::max(0.5, std::isfinite(g[i]) ? g[i] : 1.0)));
    }
}

// ---- Projections ---------------------------------------------------------------------------------

/** Panorama coordinates (in focal lengths) of the direction [r]; false if it cannot be shown. */
inline bool project(PanoProjection p, const Vec3& r, double* u, double* v) {
    switch (p) {
        case PanoProjection::SPHERICAL: {
            *u = std::atan2(r[0], r[2]);
            *v = std::atan2(r[1], std::hypot(r[0], r[2]));
            return true;
        }
        case PanoProjection::CYLINDRICAL: {
            double h = std::hypot(r[0], r[2]);
            *u = std::atan2(r[0], r[2]);
            if (h < 1e-9) return false;
            *v = r[1] / h;
            return std::fabs(*v) < 4;
        }
        case PanoProjection::PERSPECTIVE: {
            if (r[2] <= 0.25 * norm(r)) return false;
            *u = r[0] / r[2];
            *v = r[1] / r[2];
            return true;
        }
    }
    return false;
}

/** The direction at panorama coordinates (u, v), in focal lengths. */
inline Vec3 unproject(PanoProjection p, double u, double v) {
    switch (p) {
        case PanoProjection::SPHERICAL: {
            double cv = std::cos(v);
            return {std::sin(u) * cv, std::sin(v), std::cos(u) * cv};
        }
        case PanoProjection::CYLINDRICAL:
            return {std::sin(u), v, std::cos(u)};
        case PanoProjection::PERSPECTIVE:
        default:
            return {u, v, 1};
    }
}

/** Precomputed view of one shot for warping: frame pixel coordinates of a direction. */
struct ShotView {
    Mat3 rotation;
    double fpx = 0, cx = 0, cy = 0;
    int w = 0, h = 0;

    /** Continuous pixel coordinates of direction [r] in this shot; false if behind it. */
    inline bool locate(const Vec3& r, double* px, double* py) const {
        Vec3 c = apply(rotation, r);
        if (c[2] <= 1e-9) return false;
        *px = fpx * c[0] / c[2] + cx;
        *py = fpx * c[1] / c[2] + cy;
        return true;
    }

    inline bool inside(double px, double py) const { return px >= 0 && py >= 0 && px <= w && py <= h; }

    /** 1 in the middle of the shot, falling to 0 at its edges. */
    inline double centerWeight(double px, double py) const {
        double ax = 1 - std::fabs(2 * px / w - 1), ay = 1 - std::fabs(2 * py / h - 1);
        return ax * ay;
    }
};

std::vector<ShotView> viewsOf(const PanoAlignment& a, int frameWidth, int frameHeight) {
    std::vector<ShotView> views(a.cameras.size());
    for (size_t i = 0; i < a.cameras.size(); ++i) {
        ShotView& v = views[i];
        std::copy(a.cameras[i].rotation, a.cameras[i].rotation + 9, v.rotation.begin());
        v.fpx = a.focal * frameWidth;
        v.cx = frameWidth / 2.0;
        v.cy = frameHeight / 2.0;
        v.w = frameWidth;
        v.h = frameHeight;
    }
    return views;
}

/** The direction through panorama pixel (x, y) of [layout]. */
inline Vec3 rayAt(const PanoLayout& layout, double fpx, double x, double y) {
    return unproject(layout.projection, (x + layout.x + 0.5) / fpx, (y + layout.y + 0.5) / fpx);
}

}  // namespace

// ---- Public helpers ------------------------------------------------------------------------------

namespace pano {

void axisAngle(const double axis[3], double angle, double out[9]) {
    Mat3 r = rodrigues({axis[0] * angle, axis[1] * angle, axis[2] * angle});
    std::copy(r.begin(), r.end(), out);
}

double rotationDistance(const double a[9], const double b[9]) {
    Mat3 ma, mb;
    std::copy(a, a + 9, ma.begin());
    std::copy(b, b + 9, mb.begin());
    Mat3 d = mul(ma, transpose(mb));
    double c = (d[0] + d[4] + d[8] - 1) / 2;
    return std::acos(std::max(-1.0, std::min(1.0, c)));
}

void largestRectangle(const std::vector<uint8_t>& mask, int w, int h, int rect[4]) {
    rect[0] = rect[1] = rect[2] = rect[3] = 0;
    std::vector<int> heights(w, 0);
    long best = 0;
    std::vector<int> stack;
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) heights[x] = mask[static_cast<size_t>(y) * w + x] ? heights[x] + 1 : 0;
        stack.clear();
        for (int x = 0; x <= w; ++x) {
            int cur = x < w ? heights[x] : 0;
            while (!stack.empty() && heights[stack.back()] >= cur) {
                int top = stack.back();
                stack.pop_back();
                int hgt = heights[top];
                int left = stack.empty() ? 0 : stack.back() + 1;
                long area = static_cast<long>(hgt) * (x - left);
                if (area > best) {
                    best = area;
                    rect[0] = left;
                    rect[1] = y - hgt + 1;
                    rect[2] = x - left;
                    rect[3] = hgt;
                }
            }
            if (x < w) stack.push_back(x);
        }
    }
}

}  // namespace pano

// ---- Alignment -----------------------------------------------------------------------------------

bool alignPanorama(const std::vector<PanoSource>& sources, const std::vector<double>& focalHints,
                   PanoAlignment* result, const PanoProgress& progress) {
    size_t n = sources.size();
    *result = PanoAlignment();
    result->cameras.assign(n, PanoCamera());
    if (n < 2) return true;
    double aspect = static_cast<double>(sources[0].width) / sources[0].height;

    // 1. Features of every shot.
    std::vector<ShotData> shots(n);
    for (size_t i = 0; i < n; ++i) {
        if (progress && !progress(0.3f * i / n)) return false;
        shots[i] = analyze(sources[i]);
    }

    // 2. Every pair: matches, a homography and whether they really overlap.
    std::vector<std::pair<int, int>> candidates;
    for (size_t i = 0; i < n; ++i)
        for (size_t j = i + 1; j < n; ++j) candidates.push_back({static_cast<int>(i), static_cast<int>(j)});
    std::vector<PairMatches> found(candidates.size());
    std::vector<double> focals(candidates.size(), 0.0);
    std::vector<char> accepted(candidates.size(), 0);
    std::atomic<int> done{0};
    std::atomic<bool> cancelled{false};
    int threads = static_cast<int>(std::max(1u, std::min(8u, std::thread::hardware_concurrency())));
    std::vector<std::thread> pool;
    std::atomic<size_t> next{0};
    auto worker = [&] {
        for (;;) {
            size_t k = next++;
            if (k >= candidates.size() || cancelled) return;
            auto [i, j] = candidates[k];
            std::vector<Match> m = matchFeatures(shots[i].features, shots[j].features);
            double threshold = 2.5 * std::max(shots[i].unit, shots[j].unit);
            double h[9];
            std::vector<int> inliers = ransacHomography(m, threshold, h, 1234u + static_cast<uint32_t>(k));
            if (inliers.size() >= 12 && inliers.size() > 8 + 0.3 * m.size()) {
                accepted[k] = 1;
                found[k].i = i;
                found[k].j = j;
                for (int q : inliers) found[k].m.push_back(m[q]);
                focals[k] = focalFromHomography(h);
            }
            ++done;
        }
    };
    for (int t = 0; t < threads; ++t) pool.emplace_back(worker);
    // Progress is reported from this thread only: the callback may call into Java.
    while (done < static_cast<int>(candidates.size())) {
        if (progress && !progress(0.3f + 0.4f * done / std::max<size_t>(1, candidates.size()))) cancelled = true;
        if (cancelled) break;
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
    for (auto& th : pool) th.join();
    if (cancelled) return false;

    std::vector<PairMatches> pairs;
    std::vector<double> focalEstimates;
    for (size_t k = 0; k < candidates.size(); ++k) {
        if (!accepted[k]) continue;
        // At most 200 matches a pair, spread evenly, keep the adjustment quick.
        PairMatches p = std::move(found[k]);
        if (p.m.size() > 200) {
            std::vector<Match> kept;
            for (size_t q = 0; q < 200; ++q) kept.push_back(p.m[q * p.m.size() / 200]);
            p.m = std::move(kept);
        }
        pairs.push_back(std::move(p));
        if (focals[k] > 0.2 && focals[k] < 6) focalEstimates.push_back(focals[k]);
    }

    // 3. The focal length: EXIF first, else what the homographies say, else a phone's usual 26 mm.
    std::vector<double> hints;
    for (double f : focalHints)
        if (f > 0.1 && f < 20) hints.push_back(f);
    double focal;
    double spread;
    if (!hints.empty()) {
        std::nth_element(hints.begin(), hints.begin() + hints.size() / 2, hints.end());
        focal = hints[hints.size() / 2];
        spread = 0.1;
    } else if (!focalEstimates.empty()) {
        std::nth_element(focalEstimates.begin(), focalEstimates.begin() + focalEstimates.size() / 2, focalEstimates.end());
        focal = focalEstimates[focalEstimates.size() / 2];
        spread = 0.5;
    } else {
        focal = 0.75;
        spread = 0.5;
    }

    double unit = 0;
    for (const auto& s : shots) unit = std::max(unit, s.unit);
    double huber = 2.5 * unit;

    BundleState state;
    state.focal = focal;
    std::vector<bool> used(n, false);
    int reference = 0;
    double rms = 0;
    for (int round = 0; round < 4; ++round) {
        // 4. The largest group of overlapping shots, chained along the strongest overlaps.
        std::vector<int> group(n);
        std::iota(group.begin(), group.end(), 0);
        std::function<int(int)> root = [&](int x) { return group[x] == x ? x : group[x] = root(group[x]); };
        for (const auto& p : pairs) group[root(p.i)] = root(p.j);
        std::vector<int> size(n, 0);
        for (size_t i = 0; i < n; ++i) size[root(static_cast<int>(i))]++;
        int biggest = root(static_cast<int>(std::max_element(size.begin(), size.end()) - size.begin()));
        std::vector<double> strength(n, 0.0);
        for (const auto& p : pairs) {
            strength[p.i] += p.m.size();
            strength[p.j] += p.m.size();
        }
        for (size_t i = 0; i < n; ++i) used[i] = root(static_cast<int>(i)) == biggest && size[biggest] > 1;
        if (size[biggest] < 2) {
            result->cameras.assign(n, PanoCamera());
            return true;
        }
        reference = -1;
        for (size_t i = 0; i < n; ++i)
            if (used[i] && (reference < 0 || strength[i] > strength[reference])) reference = static_cast<int>(i);

        // Prim's maximum spanning tree from the reference gives every shot a first rotation.
        state.rotations.assign(n, identity());
        std::vector<bool> placed(n, false);
        placed[reference] = true;
        for (;;) {
            int bestPair = -1;
            size_t bestCount = 0;
            for (size_t k = 0; k < pairs.size(); ++k) {
                const auto& p = pairs[k];
                if (placed[p.i] == placed[p.j]) continue;
                if (p.m.size() > bestCount) {
                    bestCount = p.m.size();
                    bestPair = static_cast<int>(k);
                }
            }
            if (bestPair < 0) break;
            const auto& p = pairs[bestPair];
            std::vector<Vec3> a, b;
            for (const Match& m : p.m) {
                Vec3 ra{m.ax, m.ay, state.focal}, rb{m.bx, m.by, state.focal};
                double na = norm(ra), nb = norm(rb);
                a.push_back({ra[0] / na, ra[1] / na, ra[2] / na});
                b.push_back({rb[0] / nb, rb[1] / nb, rb[2] / nb});
            }
            Mat3 rij = rotationBetween(a, b);  // R_i R_j^T
            if (placed[p.i]) {
                state.rotations[p.j] = mul(transpose(rij), state.rotations[p.i]);
                placed[p.j] = true;
            } else {
                state.rotations[p.i] = mul(rij, state.rotations[p.j]);
                placed[p.i] = true;
            }
        }

        // 5. Bundle adjustment of every overlap at once.
        std::vector<int> cameraIndex(n, -1);
        int blocks = 0;
        for (size_t i = 0; i < n; ++i)
            if (used[i] && static_cast<int>(i) != reference) cameraIndex[i] = blocks++;
        std::vector<PairMatches> active;
        for (const auto& p : pairs)
            if (used[p.i] && used[p.j]) active.push_back(p);
        float base = 0.7f + 0.07f * round;
        PanoProgress sub = [&](float f) { return !progress || progress(base + 0.07f * f); };
        rms = bundleAdjust(active, cameraIndex, blocks, focal, spread, huber, &state, sub);
        if (rms < 0) return false;

        // A pair that still disagrees was a false match (repeating windows, two similar trees):
        // drop the worst and adjust again.
        int worst = -1;
        double worstError = 4 * huber;
        for (size_t k = 0; k < pairs.size(); ++k) {
            if (!used[pairs[k].i]) continue;
            double e = pairError(pairs[k], state);
            if (e > worstError) {
                worstError = e;
                worst = static_cast<int>(k);
            }
        }
        if (worst < 0) break;
        pairs.erase(pairs.begin() + worst);
    }

    // 6. Level horizon, then exposure.
    levelHorizon(&state.rotations, used, reference);
    result->focal = state.focal;
    result->reference = reference;
    result->error = rms * 1000;
    for (size_t i = 0; i < n; ++i) {
        result->cameras[i].used = used[i];
        std::copy(state.rotations[i].begin(), state.rotations[i].end(), result->cameras[i].rotation);
    }
    for (const auto& p : pairs)
        if (used[p.i] && used[p.j]) result->pairs++;
    compensateGains(shots, state, used, aspect, &result->cameras);
    if (progress) progress(1.0f);
    return true;
}

// ---- Layout --------------------------------------------------------------------------------------

bool layoutPanorama(const PanoAlignment& alignment, int frameWidth, int frameHeight, PanoProjection projection,
                    bool crop, PanoLayout* layout) {
    *layout = PanoLayout();
    layout->projection = projection;
    layout->frameWidth = frameWidth;
    layout->frameHeight = frameHeight;
    std::vector<ShotView> views = viewsOf(alignment, frameWidth, frameHeight);
    double fpx = alignment.focal * frameWidth;
    if (fpx <= 0) return false;
    bool wraps = projection != PanoProjection::PERSPECTIVE;
    double minU = 1e30, maxU = -1e30, minV = 1e30, maxV = -1e30;
    bool any = false;
    const int steps = 48;
    for (size_t i = 0; i < views.size(); ++i) {
        if (!alignment.cameras[i].used) continue;
        any = true;
        const ShotView& v = views[i];
        Mat3 back = transpose(v.rotation);
        double prevU = 0;
        bool first = true, straddles = false;
        double sMinU = 1e30, sMaxU = -1e30;
        for (int k = 0; k < 4 * steps; ++k) {
            int side = k / steps;
            double t = static_cast<double>(k % steps) / steps;
            double px = side == 0 ? t * v.w : side == 1 ? v.w : side == 2 ? (1 - t) * v.w : 0;
            double py = side == 0 ? 0 : side == 1 ? t * v.h : side == 2 ? v.h : (1 - t) * v.h;
            Vec3 r = apply(back, {px - v.cx, py - v.cy, v.fpx});
            double u, w;
            if (!project(projection, r, &u, &w)) {
                if (projection == PanoProjection::PERSPECTIVE) {
                    layout->tooWide = true;
                    return true;
                }
                continue;
            }
            if (!first && wraps && std::fabs(u - prevU) > PI) straddles = true;
            first = false;
            prevU = u;
            sMinU = std::min(sMinU, u);
            sMaxU = std::max(sMaxU, u);
            minV = std::min(minV, w);
            maxV = std::max(maxV, w);
        }
        if (straddles) {
            sMinU = -PI;
            sMaxU = PI;
        }
        // A shot that sees straight up or down covers every direction around the pole.
        if (projection == PanoProjection::SPHERICAL) {
            for (int pole = -1; pole <= 1; pole += 2) {
                double px, py;
                if (v.locate({0, static_cast<double>(pole), 0}, &px, &py) && v.inside(px, py)) {
                    sMinU = -PI;
                    sMaxU = PI;
                    if (pole < 0) minV = -PI / 2;
                    else maxV = PI / 2;
                }
            }
        }
        minU = std::min(minU, sMinU);
        maxU = std::max(maxU, sMaxU);
    }
    if (!any || minU > maxU || minV > maxV) return false;
    if (wraps) {
        minU = std::max(minU, -PI);
        maxU = std::min(maxU, PI);
    }
    layout->x = static_cast<int>(std::floor(minU * fpx));
    layout->y = static_cast<int>(std::floor(minV * fpx));
    layout->width = static_cast<int>(std::ceil(maxU * fpx)) - layout->x;
    layout->height = static_cast<int>(std::ceil(maxV * fpx)) - layout->y;
    if (layout->width <= 0 || layout->height <= 0) return false;
    if (static_cast<double>(layout->width) * layout->height > 2e9) {
        layout->tooWide = true;
        return true;
    }
    if (!crop) return true;

    // The largest rectangle inside the covered area, found on a coarse grid of the panorama.
    double cell = std::max(1.0, std::max(layout->width, layout->height) / 1200.0);
    int mw = std::max(1, static_cast<int>(layout->width / cell)), mh = std::max(1, static_cast<int>(layout->height / cell));
    std::vector<uint8_t> mask(static_cast<size_t>(mw) * mh, 0);
    parallelFor(mh, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < mw; ++x) {
                // The cell's four corners must all be covered.
                bool covered = true;
                for (int c = 0; c < 4 && covered; ++c) {
                    double px = (x + (c & 1)) * cell - 0.5, py = (y + (c >> 1)) * cell - 0.5;
                    Vec3 r = rayAt(*layout, fpx, std::min(px, layout->width - 1.0), std::min(py, layout->height - 1.0));
                    bool in = false;
                    for (size_t i = 0; i < views.size() && !in; ++i) {
                        if (!alignment.cameras[i].used) continue;
                        double sx, sy;
                        in = views[i].locate(r, &sx, &sy) && sx >= 0.5 && sy >= 0.5 && sx <= views[i].w - 0.5 &&
                             sy <= views[i].h - 0.5;
                    }
                    covered = in;
                }
                mask[static_cast<size_t>(y) * mw + x] = covered ? 1 : 0;
            }
        }
    });
    int rect[4];
    pano::largestRectangle(mask, mw, mh, rect);
    if (rect[2] <= 0 || rect[3] <= 0) return true;  // nothing fully covered: keep everything
    int x0 = static_cast<int>(std::ceil(rect[0] * cell)), y0 = static_cast<int>(std::ceil(rect[1] * cell));
    int x1 = std::min(layout->width, static_cast<int>(std::floor((rect[0] + rect[2]) * cell)));
    int y1 = std::min(layout->height, static_cast<int>(std::floor((rect[1] + rect[3]) * cell)));
    if (x1 - x0 < 8 || y1 - y0 < 8) return true;
    layout->x += x0;
    layout->y += y0;
    layout->width = x1 - x0;
    layout->height = y1 - y0;
    layout->cropped = true;
    return true;
}

// ---- Blending ------------------------------------------------------------------------------------

struct PanoBlender::Impl {
    PanoAlignment alignment;
    PanoLayout layout;
    std::vector<ShotView> views;
    double fpx = 0;
    int levels = 1;
    /** Per panorama pixel: the shot it is taken from at the finest level, 255 for none. */
    std::vector<uint8_t> label;
    bool labelled = false;
    /** Per level: blended band of red, green, blue and the weights summed into it. */
    std::vector<std::array<Plane, 4>> bands;

    /** Collapses the bands into bands[0], the finished panorama; false if cancelled. */
    bool collapse(const PanoProgress& progress);

    void makeLabels() {
        int w = layout.width, h = layout.height;
        label.assign(static_cast<size_t>(w) * h, 255);
        parallelFor(h, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                for (int x = 0; x < w; ++x) {
                    Vec3 r = rayAt(layout, fpx, x, y);
                    double best = 0;
                    int pick = 255;
                    for (size_t i = 0; i < views.size(); ++i) {
                        if (!alignment.cameras[i].used) continue;
                        double px, py;
                        if (!views[i].locate(r, &px, &py) || !views[i].inside(px, py)) continue;
                        double weight = views[i].centerWeight(px, py) + 1e-9;
                        if (weight > best) {
                            best = weight;
                            pick = static_cast<int>(i);
                        }
                    }
                    label[static_cast<size_t>(y) * w + x] = static_cast<uint8_t>(pick);
                }
            }
        });
        labelled = true;
    }
};

bool PanoBlender::Impl::collapse(const PanoProgress& progress) {
    Impl& d = *this;
    if (!d.labelled) d.makeLabels();
    // Normalize every band by its weights, then add them up from the coarsest.
    for (int l = d.levels - 1; l >= 0; --l) {
        if (progress && !progress(0.6f * (d.levels - 1 - l) / d.levels)) return false;
        auto& band = d.bands[l];
        size_t count = band[3].v.size();
        for (size_t i = 0; i < count; ++i) {
            float w = band[3].v[i];
            for (int c = 0; c < 3; ++c) band[c].v[i] = w > 1e-8f ? band[c].v[i] / w : 0.0f;
        }
        if (l < d.levels - 1) {
            const auto& coarse = d.bands[l + 1];
            parallelFor(band[0].h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y)
                    for (int x = 0; x < band[0].w; ++x)
                        for (int c = 0; c < 3; ++c) band[c].v[static_cast<size_t>(y) * band[0].w + x] += expandAt(coarse[c], x, y);
            });
            d.bands[l + 1] = {};  // done with it: free the memory
        }
    }
    if (progress && !progress(0.7f)) return false;
    auto& image = d.bands[0];
    // Where no shot reaches (edges left uncropped), carry the nearby colors in smoothly.
    Plane& covered = image[3];
    bool gaps = false;
    for (size_t i = 0; i < d.label.size(); ++i) {
        covered.v[i] = d.label[i] != 255 ? 1.0f : 0.0f;
        gaps |= d.label[i] == 255;
    }
    if (gaps) pushPullFill({&image[0], &image[1], &image[2]}, covered);
    return !progress || progress(0.9f);
}

PanoBlender::PanoBlender(const PanoAlignment& alignment, const PanoLayout& layout) : impl_(new Impl) {
    impl_->alignment = alignment;
    impl_->layout = layout;
    impl_->views = viewsOf(alignment, layout.frameWidth, layout.frameHeight);
    impl_->fpx = alignment.focal * layout.frameWidth;
    int smaller = std::max(1, std::min(layout.width, layout.height));
    // Bands down to about 16 pixels, at most 7: wide enough to hide exposure steps, sharp at the seam.
    impl_->levels = std::max(1, std::min(7, static_cast<int>(std::floor(std::log2(smaller / 16.0))) + 1));
    int w = layout.width, h = layout.height;
    for (int l = 0; l < impl_->levels; ++l) {
        std::array<Plane, 4> band = {Plane(w, h), Plane(w, h), Plane(w, h), Plane(w, h)};
        impl_->bands.push_back(std::move(band));
        w = (w + 1) / 2;
        h = (h + 1) / 2;
    }
}

PanoBlender::~PanoBlender() = default;

int PanoBlender::width() const { return impl_->layout.width; }

int PanoBlender::height() const { return impl_->layout.height; }

int64_t PanoBlender::bytesPerPixel() {
    // Four float planes over a pyramid (4/3 of the base), plus the label map.
    return 4 * 4 * 4 / 3 + 1 + 1;
}

bool PanoBlender::add(int index, const PanoSource& source, const PanoProgress& progress) {
    Impl& d = *impl_;
    if (index < 0 || index >= static_cast<int>(d.views.size()) || !d.alignment.cameras[index].used) return true;
    if (source.width != d.layout.frameWidth || source.height != d.layout.frameHeight) return true;
    if (!d.labelled) d.makeLabels();
    if (progress && !progress(0.05f)) return false;
    int W = d.layout.width, H = d.layout.height;

    // The shot's part of the panorama, with room for the coarse bands to spread past its seams.
    int minX = W, minY = H, maxX = -1, maxY = -1;
    for (int y = 0; y < H; ++y) {
        const uint8_t* row = &d.label[static_cast<size_t>(y) * W];
        for (int x = 0; x < W; ++x) {
            if (row[x] != index) continue;
            minX = std::min(minX, x);
            maxX = std::max(maxX, x);
            minY = std::min(minY, y);
            maxY = std::max(maxY, y);
        }
    }
    if (maxX < 0) return true;  // every pixel is better taken from other shots
    int step = 1 << (d.levels - 1);
    int margin = 2 * step + 8;
    int bx = std::max(0, minX - margin) / step * step, by = std::max(0, minY - margin) / step * step;
    int ex = std::min(W, maxX + 1 + margin), ey = std::min(H, maxY + 1 + margin);
    int bw = ex - bx, bh = ey - by;

    const ShotView& view = d.views[index];
    const float* gain = d.alignment.cameras[index].gain;
    std::array<Plane, 3> color = {Plane(bw, bh), Plane(bw, bh), Plane(bw, bh)};
    Plane valid(bw, bh), mask(bw, bh);
    parallelFor(bh, [&](int y0, int y1) {
        float a[3], b[3], c[3], e[3];
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < bw; ++x) {
                size_t i = static_cast<size_t>(y) * bw + x;
                mask.v[i] = d.label[static_cast<size_t>(y + by) * W + x + bx] == index ? 1.0f : 0.0f;
                Vec3 r = rayAt(d.layout, d.fpx, x + bx, y + by);
                double px, py;
                if (!view.locate(r, &px, &py) || !view.inside(px, py)) continue;
                double fx = std::min(std::max(px - 0.5, 0.0), source.width - 1.0);
                double fy = std::min(std::max(py - 0.5, 0.0), source.height - 1.0);
                int x0 = static_cast<int>(fx), y0i = static_cast<int>(fy);
                int x1 = std::min(x0 + 1, source.width - 1), y1i = std::min(y0i + 1, source.height - 1);
                float ax = static_cast<float>(fx - x0), ay = static_cast<float>(fy - y0i);
                readRgb(source, x0, y0i, a);
                readRgb(source, x1, y0i, b);
                readRgb(source, x0, y1i, c);
                readRgb(source, x1, y1i, e);
                for (int k = 0; k < 3; ++k) {
                    float v = (a[k] * (1 - ax) + b[k] * ax) * (1 - ay) + (c[k] * (1 - ax) + e[k] * ax) * ay;
                    color[k].v[i] = v * gain[k];
                }
                valid.v[i] = 1.0f;
            }
        }
    });
    if (progress && !progress(0.4f)) return false;
    // Outside the shot the colors are made up from its edges, so coarse bands do not pull in black.
    pushPullFill({&color[0], &color[1], &color[2]}, valid);
    if (progress && !progress(0.6f)) return false;

    // Gaussian pyramids of the colors and the mask; each band is a level minus the next one up.
    std::vector<std::array<Plane, 4>> pyr;
    pyr.push_back({std::move(color[0]), std::move(color[1]), std::move(color[2]), std::move(mask)});
    for (int l = 1; l < d.levels; ++l) {
        std::array<Plane, 4> next;
        for (int c = 0; c < 4; ++c) next[c] = reduce(pyr.back()[c]);
        pyr.push_back(std::move(next));
    }
    for (int l = 0; l < d.levels; ++l) {
        auto& band = d.bands[l];
        const auto& here = pyr[l];
        int ox = bx >> l, oy = by >> l;
        bool top = l == d.levels - 1;
        parallelFor(here[0].h, [&](int y0, int y1) {
            for (int y = y0; y < y1; ++y) {
                if (y + oy >= band[0].h) break;
                for (int x = 0; x < here[0].w; ++x) {
                    if (x + ox >= band[0].w) break;
                    float weight = here[3].at(x, y);
                    if (weight <= 1e-6f) continue;
                    size_t o = static_cast<size_t>(y + oy) * band[0].w + x + ox;
                    for (int c = 0; c < 3; ++c) {
                        float v = here[c].at(x, y);
                        if (!top) v -= expandAt(pyr[l + 1][c], x, y);
                        band[c].v[o] += v * weight;
                    }
                    band[3].v[o] += weight;
                }
            }
        });
    }
    if (progress) progress(1.0f);
    return true;
}

bool PanoBlender::finish(uint8_t* out, int stride, const PanoProgress& progress) {
    if (!impl_->collapse(progress)) return false;
    Impl& d = *impl_;
    auto& image = d.bands[0];
    int W = d.layout.width, H = d.layout.height;
    parallelFor(H, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            uint8_t* row = out + static_cast<size_t>(y) * stride;
            for (int x = 0; x < W; ++x) {
                size_t i = static_cast<size_t>(y) * W + x;
                for (int c = 0; c < 3; ++c) {
                    float v = image[c].v[i];
                    row[4 * x + c] = static_cast<uint8_t>(std::lround(std::min(1.0f, std::max(0.0f, v)) * 255));
                }
                row[4 * x + 3] = 255;
            }
        }
    });
    if (progress) progress(1.0f);
    return true;
}

bool PanoBlender::collapse(const PanoProgress& progress) { return impl_->collapse(progress); }

void PanoBlender::row(int y, float* rgb) const {
    const Impl& d = *impl_;
    const auto& image = d.bands[0];
    const int W = d.layout.width;
    const size_t base = static_cast<size_t>(y) * W;
    for (int x = 0; x < W; ++x)
        for (int c = 0; c < 3; ++c) rgb[3 * x + c] = image[c].v[base + x];
}

}  // namespace photograin
