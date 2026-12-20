// SPDX-License-Identifier: GPL-3.0-or-later
#include "focus_stack.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <thread>

namespace photograin {
namespace {

/** Runs [body](begin, end) over [0, n) split across the CPU cores. */
template <typename F>
void parallelFor(int n, F body) {
    int threads = static_cast<int>(std::max(1u, std::min(8u, std::thread::hardware_concurrency())));
    if (n < 64 || threads == 1) {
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

/** Half float to float, without a table: frames are read once each. */
inline float halfToFloat(uint16_t h) {
    int exponent = (h >> 10) & 0x1F;
    int mantissa = h & 0x3FF;
    float v;
    if (exponent == 0) {
        v = std::ldexp(static_cast<float>(mantissa), -24);
    } else if (exponent == 31) {
        v = mantissa == 0 ? 1.0f : 0.0f;
    } else {
        v = std::ldexp(static_cast<float>(mantissa + 1024), exponent - 25);
    }
    return (h & 0x8000) ? -v : v;
}

/** Pixel (x, y) of [s] as RGB in 0..1. */
inline void readRgb(const HdrSource& s, int x, int y, float* rgb) {
    if (s.half) {
        const auto* p = reinterpret_cast<const uint16_t*>(static_cast<const uint8_t*>(s.pixels) +
                                                          static_cast<size_t>(y) * s.stride) + 4 * x;
        for (int c = 0; c < 3; ++c) rgb[c] = std::min(1.0f, std::max(0.0f, halfToFloat(p[c])));
    } else {
        const uint8_t* p = static_cast<const uint8_t*>(s.pixels) + static_cast<size_t>(y) * s.stride + 4 * x;
        for (int c = 0; c < 3; ++c) rgb[c] = p[c] * (1.0f / 255.0f);
    }
}

inline int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

/** Catmull-Rom weights of the 4 samples around a position [f] (0..1) past the second one. */
inline void cubicWeights(float f, float* w) {
    const float f2 = f * f, f3 = f2 * f;
    w[0] = 0.5f * (-f3 + 2 * f2 - f);
    w[1] = 0.5f * (3 * f3 - 5 * f2 + 2);
    w[2] = 0.5f * (-3 * f3 + 4 * f2 + f);
    w[3] = 0.5f * (f3 - f2);
}

struct Plane {
    int w = 0, h = 0;
    std::vector<float> v;
    Plane() = default;
    Plane(int w_, int h_) : w(w_), h(h_), v(static_cast<size_t>(w_) * h_, 0.0f) {}
    float* row(int y) { return v.data() + static_cast<size_t>(y) * w; }
    const float* row(int y) const { return v.data() + static_cast<size_t>(y) * w; }
    float at(int x, int y) const { return v[static_cast<size_t>(clampi(y, 0, h - 1)) * w + clampi(x, 0, w - 1)]; }
    /** Bilinear sample; positions outside are clamped to the edge. */
    float sample(float x, float y) const {
        int x0 = static_cast<int>(std::floor(x)), y0 = static_cast<int>(std::floor(y));
        float fx = x - x0, fy = y - y0;
        float top = at(x0, y0) * (1 - fx) + at(x0 + 1, y0) * fx;
        float bottom = at(x0, y0 + 1) * (1 - fx) + at(x0 + 1, y0 + 1) * fx;
        return top * (1 - fy) + bottom * fy;
    }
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

/** Taps and weights that expand a coarse line of [coarse] samples to [fine] samples. */
struct Taps {
    std::vector<std::array<int, 3>> index;
    std::vector<std::array<float, 3>> weight;
};

Taps expandTaps(int fine, int coarse) {
    Taps t;
    t.index.resize(fine);
    t.weight.resize(fine);
    for (int x = 0; x < fine; ++x) {
        if (x % 2 == 0) {
            int j = x / 2;
            t.index[x] = {clampi(j - 1, 0, coarse - 1), clampi(j, 0, coarse - 1), clampi(j + 1, 0, coarse - 1)};
            t.weight[x] = {1 / 8.0f, 6 / 8.0f, 1 / 8.0f};
        } else {
            int j = (x - 1) / 2;
            t.index[x] = {clampi(j, 0, coarse - 1), clampi(j + 1, 0, coarse - 1), clampi(j + 1, 0, coarse - 1)};
            t.weight[x] = {0.5f, 0.5f, 0.0f};
        }
    }
    return t;
}

inline float expandAt(const Plane& coarse, const Taps& tx, const Taps& ty, int x, int y) {
    float sum = 0;
    for (int a = 0; a < 3; ++a) {
        float wy = ty.weight[y][a];
        if (wy == 0) continue;
        const float* r = coarse.row(ty.index[y][a]);
        sum += wy * (tx.weight[x][0] * r[tx.index[x][0]] + tx.weight[x][1] * r[tx.index[x][1]] +
                     tx.weight[x][2] * r[tx.index[x][2]]);
    }
    return sum;
}

std::vector<Plane> gaussianPyramid(Plane base, int levels) {
    std::vector<Plane> pyr;
    pyr.reserve(levels);
    pyr.push_back(std::move(base));
    for (int i = 1; i < levels; ++i) pyr.push_back(reduce(pyr.back()));
    return pyr;
}

/** Solves the 4 x 4 system [m] d = [v] by elimination with pivoting; false if singular. */
bool solve4(double m[4][4], double v[4], double d[4]) {
    for (int c = 0; c < 4; ++c) {
        int pivot = c;
        for (int r = c + 1; r < 4; ++r) if (std::fabs(m[r][c]) > std::fabs(m[pivot][c])) pivot = r;
        if (std::fabs(m[pivot][c]) < 1e-12) return false;
        if (pivot != c) {
            for (int k = 0; k < 4; ++k) std::swap(m[c][k], m[pivot][k]);
            std::swap(v[c], v[pivot]);
        }
        for (int r = c + 1; r < 4; ++r) {
            double f = m[r][c] / m[c][c];
            for (int k = c; k < 4; ++k) m[r][k] -= f * m[c][k];
            v[r] -= f * v[c];
        }
    }
    for (int r = 3; r >= 0; --r) {
        double s = v[r];
        for (int k = r + 1; k < 4; ++k) s -= m[r][k] * d[k];
        d[r] = s / m[r][r];
    }
    return true;
}

/** [g] as floats with its mean removed: defocus changes contrast but not the average. */
Plane centered(const std::vector<uint8_t>& g, int w, int h) {
    Plane p(w, h);
    double sum = 0;
    for (size_t i = 0; i < g.size(); ++i) sum += g[i];
    float mean = static_cast<float>(sum / std::max<size_t>(1, g.size()) / 255.0);
    for (size_t i = 0; i < g.size(); ++i) p.v[i] = g[i] / 255.0f - mean;
    return p;
}

}  // namespace

std::vector<uint8_t> grayOf(const HdrSource& s) {
    std::vector<uint8_t> g(static_cast<size_t>(s.width) * s.height);
    parallelFor(s.height, [&](int y0, int y1) {
        float rgb[3];
        for (int y = y0; y < y1; ++y) {
            for (int x = 0; x < s.width; ++x) {
                readRgb(s, x, y, rgb);
                float v = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
                g[static_cast<size_t>(y) * s.width + x] = static_cast<uint8_t>(std::lround(v * 255));
            }
        }
    });
    return g;
}

bool estimateSimilarity(const std::vector<uint8_t>& fixed, const std::vector<uint8_t>& moving, int w, int h,
                        Similarity* out) {
    int levels = 1;
    while (levels < 8 && std::min(w, h) >> levels >= 24) ++levels;
    std::vector<Plane> fp = gaussianPyramid(centered(fixed, w, h), levels);
    std::vector<Plane> mp = gaussianPyramid(centered(moving, w, h), levels);

    double a = 1, b = 0, tx = 0, ty = 0;
    bool any = false;
    for (int level = levels - 1; level >= 0; --level) {
        const Plane& f = fp[level];
        const Plane& m = mp[level];
        // Gradients of the moving image, for the Jacobian.
        Plane gx(m.w, m.h), gy(m.w, m.h);
        for (int y = 0; y < m.h; ++y) {
            for (int x = 0; x < m.w; ++x) {
                gx.row(y)[x] = 0.5f * (m.at(x + 1, y) - m.at(x - 1, y));
                gy.row(y)[x] = 0.5f * (m.at(x, y + 1) - m.at(x, y - 1));
            }
        }
        const double cx = (f.w - 1) / 2.0, cy = (f.h - 1) / 2.0;
        const int margin = 2;
        for (int iter = 0; iter < 40; ++iter) {
            double jtj[4][4] = {};
            double jtr[4] = {};
            long used = 0;
            for (int y = margin; y < f.h - margin; ++y) {
                const double dy = y - cy;
                for (int x = margin; x < f.w - margin; ++x) {
                    const double dx = x - cx;
                    const double qx = cx + a * dx - b * dy + tx;
                    const double qy = cy + b * dx + a * dy + ty;
                    if (qx < 1 || qy < 1 || qx > m.w - 2 || qy > m.h - 2) continue;
                    const float fxs = static_cast<float>(qx), fys = static_cast<float>(qy);
                    double r = m.sample(fxs, fys) - f.row(y)[x];
                    const double ggx = gx.sample(fxs, fys), ggy = gy.sample(fxs, fys);
                    // Huber weight: a few pixels that changed a lot (now in focus) must not pull the fit.
                    const double k = 0.05;
                    const double weight = std::fabs(r) <= k ? 1.0 : k / std::fabs(r);
                    const double j[4] = {ggx * dx + ggy * dy, -ggx * dy + ggy * dx, ggx, ggy};
                    for (int p = 0; p < 4; ++p) {
                        jtr[p] += weight * j[p] * r;
                        for (int q = p; q < 4; ++q) jtj[p][q] += weight * j[p] * j[q];
                    }
                    ++used;
                }
            }
            if (used < 64) break;
            for (int p = 0; p < 4; ++p) for (int q = 0; q < p; ++q) jtj[p][q] = jtj[q][p];
            double d[4];
            if (!solve4(jtj, jtr, d)) break;
            any = true;
            a -= d[0];
            b -= d[1];
            tx -= d[2];
            ty -= d[3];
            // Converged when no pixel of the image moves by more than a hundredth of a pixel.
            double reach = std::max(f.w, f.h) / 2.0;
            if (std::fabs(d[0]) * reach < 0.01 && std::fabs(d[1]) * reach < 0.01 && std::fabs(d[2]) < 0.01 &&
                std::fabs(d[3]) < 0.01) {
                break;
            }
        }
        if (level > 0) {
            tx *= 2;
            ty *= 2;
        }
    }
    double scale = std::hypot(a, b);
    bool plausible = any && scale > 0.8 && scale < 1.25 && std::fabs(std::atan2(b, a)) < 0.2 &&
                     std::fabs(tx) < 0.25 * w && std::fabs(ty) < 0.25 * h;
    if (!plausible) return false;
    out->a = static_cast<float>(a);
    out->b = static_cast<float>(b);
    out->tx = static_cast<float>(tx);
    out->ty = static_cast<float>(ty);
    return true;
}

struct FocusFuser::State {
    int w = 0, h = 0, levels = 1, count = 0;
    std::vector<int> lw, lh;
    std::vector<Taps> tx, ty;
    /** The merged Laplacian pyramid per channel; its coarsest level holds the sum over the frames. */
    std::array<std::vector<Plane>, 3> merged;
    /** Per coefficient, the local contrast of the frame it was taken from. */
    std::vector<Plane> best;
};

FocusFuser::FocusFuser(int width, int height) : state_(new State) {
    State& s = *state_;
    s.w = width;
    s.h = height;
    while (s.levels < 12 && std::min(width, height) >> s.levels >= 16) ++s.levels;
    s.lw.push_back(width);
    s.lh.push_back(height);
    for (int i = 1; i < s.levels; ++i) {
        s.lw.push_back((s.lw.back() + 1) / 2);
        s.lh.push_back((s.lh.back() + 1) / 2);
    }
    s.tx.resize(s.levels);
    s.ty.resize(s.levels);
    for (int i = 0; i + 1 < s.levels; ++i) {
        s.tx[i] = expandTaps(s.lw[i], s.lw[i + 1]);
        s.ty[i] = expandTaps(s.lh[i], s.lh[i + 1]);
    }
    for (int i = 0; i < s.levels; ++i) {
        for (int c = 0; c < 3; ++c) s.merged[c].emplace_back(s.lw[i], s.lh[i]);
        s.best.emplace_back(s.lw[i], s.lh[i]);
        std::fill(s.best.back().v.begin(), s.best.back().v.end(), -1.0f);
    }
}

FocusFuser::~FocusFuser() = default;

int FocusFuser::frames() const { return state_->count; }

void FocusFuser::add(const HdrSource& frame, const Similarity& t, int cropX, int cropY) {
    State& s = *state_;
    const int w = s.w, h = s.h, levels = s.levels;
    const float cx = (frame.width - 1) / 2.0f, cy = (frame.height - 1) / 2.0f;

    // The frame resampled onto the output, one plane per channel. Catmull-Rom keeps the fine
    // detail that bilinear sampling would soften, and fine detail is what the merge is about.
    std::array<Plane, 3> rgb{Plane(w, h), Plane(w, h), Plane(w, h)};
    parallelFor(h, [&](int y0, int y1) {
        float px[3];
        for (int y = y0; y < y1; ++y) {
            const float dy = cropY + y - cy;
            for (int x = 0; x < w; ++x) {
                const float dx = cropX + x - cx;
                const float qx = cx + t.a * dx - t.b * dy + t.tx;
                const float qy = cy + t.b * dx + t.a * dy + t.ty;
                const int ix = static_cast<int>(std::floor(qx)), iy = static_cast<int>(std::floor(qy));
                float wx[4], wy[4];
                cubicWeights(qx - ix, wx);
                cubicWeights(qy - iy, wy);
                float sum[3] = {0, 0, 0};
                for (int j = 0; j < 4; ++j) {
                    const int sy = clampi(iy - 1 + j, 0, frame.height - 1);
                    float rowSum[3] = {0, 0, 0};
                    for (int i = 0; i < 4; ++i) {
                        readRgb(frame, clampi(ix - 1 + i, 0, frame.width - 1), sy, px);
                        for (int c = 0; c < 3; ++c) rowSum[c] += wx[i] * px[c];
                    }
                    for (int c = 0; c < 3; ++c) sum[c] += wy[j] * rowSum[c];
                }
                for (int c = 0; c < 3; ++c) rgb[c].row(y)[x] = std::min(1.0f, std::max(0.0f, sum[c]));
            }
        }
    });

    // Which coefficients this frame wins: where its local contrast beats every frame so far.
    std::vector<std::vector<uint8_t>> wins(levels);
    {
        Plane luma(w, h);
        for (size_t p = 0; p < luma.v.size(); ++p) {
            luma.v[p] = 0.2126f * rgb[0].v[p] + 0.7152f * rgb[1].v[p] + 0.0722f * rgb[2].v[p];
        }
        std::vector<Plane> lp = gaussianPyramid(std::move(luma), levels);
        for (int i = 0; i + 1 < levels; ++i) {
            const Plane& g = lp[i];
            Plane detail(g.w, g.h);
            parallelFor(g.h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    for (int x = 0; x < g.w; ++x) {
                        detail.row(y)[x] = std::fabs(g.row(y)[x] - expandAt(lp[i + 1], s.tx[i], s.ty[i], x, y));
                    }
                }
            });
            wins[i].assign(static_cast<size_t>(g.w) * g.h, 0);
            Plane& best = s.best[i];
            parallelFor(g.h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    for (int x = 0; x < g.w; ++x) {
                        // Contrast over a 5 x 5 window, so one noisy pixel does not decide.
                        float sum = 0;
                        for (int j = -2; j <= 2; ++j) {
                            for (int k = -2; k <= 2; ++k) sum += detail.at(x + k, y + j);
                        }
                        if (sum > best.row(y)[x]) {
                            best.row(y)[x] = sum;
                            wins[i][static_cast<size_t>(y) * g.w + x] = 1;
                        }
                    }
                }
            });
        }
    }

    for (int c = 0; c < 3; ++c) {
        std::vector<Plane> gp = gaussianPyramid(std::move(rgb[c]), levels);
        for (int i = 0; i < levels; ++i) {
            Plane& acc = s.merged[c][i];
            const Plane& g = gp[i];
            const bool last = i + 1 == levels;
            parallelFor(g.h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    float* ar = acc.row(y);
                    const float* gr = g.row(y);
                    for (int x = 0; x < g.w; ++x) {
                        if (last) {
                            ar[x] += gr[x];
                        } else if (wins[i][static_cast<size_t>(y) * g.w + x]) {
                            ar[x] = gr[x] - expandAt(gp[i + 1], s.tx[i], s.ty[i], x, y);
                        }
                    }
                }
            });
        }
    }
    ++s.count;
}

void FocusFuser::finish(uint8_t* out, int stride) {
    State& s = *state_;
    const int levels = s.levels;
    const float inverse = 1.0f / std::max(1, s.count);
    for (int c = 0; c < 3; ++c) {
        for (float& v : s.merged[c][levels - 1].v) v *= inverse;
        for (int i = levels - 2; i >= 0; --i) {
            Plane& fine = s.merged[c][i];
            const Plane& coarse = s.merged[c][i + 1];
            parallelFor(fine.h, [&](int y0, int y1) {
                for (int y = y0; y < y1; ++y) {
                    float* fr = fine.row(y);
                    for (int x = 0; x < fine.w; ++x) fr[x] += expandAt(coarse, s.tx[i], s.ty[i], x, y);
                }
            });
            s.merged[c][i + 1] = Plane();
        }
    }
    parallelFor(s.h, [&](int y0, int y1) {
        for (int y = y0; y < y1; ++y) {
            uint8_t* o = out + static_cast<size_t>(y) * stride;
            for (int x = 0; x < s.w; ++x) {
                for (int c = 0; c < 3; ++c) {
                    float v = std::min(1.0f, std::max(0.0f, s.merged[c][0].row(y)[x]));
                    o[4 * x + c] = static_cast<uint8_t>(v * 255 + 0.5f);
                }
                o[4 * x + 3] = 255;
            }
        }
    });
}

}  // namespace photograin
