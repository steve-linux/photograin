// SPDX-License-Identifier: GPL-3.0-or-later
// Host test of the portable focus stacking (app/src/main/cpp/focus_stack.cpp): three synthetic
// frames of one scene, each sharp in a different band, the later ones slightly magnified and
// shifted as focus breathing and a handheld camera do.
//   g++ -O2 -std=c++17 -pthread -I../../app/src/main/cpp focus_test.cpp ../../app/src/main/cpp/focus_stack.cpp -o focus_test && ./focus_test
#include <cmath>
#include <cstdio>
#include <vector>

#include "focus_stack.h"

using namespace photograin;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++failures;
}

const int W = 640, H = 480;

/** Irregular detail everywhere, so blur shows and frames can be lined up. */
std::vector<float> makeScene() {
    std::vector<float> t(W * H, 0.5f);
    unsigned seed = 4242;
    auto rnd = [&] { seed = seed * 1103515245u + 12345u; return (seed >> 8) % 100000 / 100000.0f; };
    for (int i = 0; i < 2500; ++i) {
        int size = 2 + static_cast<int>(rnd() * 30);
        int x0 = static_cast<int>(rnd() * W), y0 = static_cast<int>(rnd() * H);
        float v = (rnd() - 0.5f) * 0.5f;
        for (int y = y0; y < std::min(H, y0 + size); ++y)
            for (int x = x0; x < std::min(W, x0 + size); ++x) t[y * W + x] += v;
    }
    for (float& v : t) v = std::fmin(0.95f, std::fmax(0.05f, v));
    return t;
}

std::vector<float> boxBlur(const std::vector<float>& in, int r) {
    std::vector<float> tmp(in.size()), out(in.size());
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            float s = 0;
            for (int k = -r; k <= r; ++k) s += in[y * W + std::min(W - 1, std::max(0, x + k))];
            tmp[y * W + x] = s / (2 * r + 1);
        }
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x) {
            float s = 0;
            for (int k = -r; k <= r; ++k) s += tmp[std::min(H - 1, std::max(0, y + k)) * W + x];
            out[y * W + x] = s / (2 * r + 1);
        }
    return out;
}

/** Catmull-Rom sample, as a camera's or editor's resize would keep the detail. */
float sample(const std::vector<float>& img, float x, float y) {
    int ix = static_cast<int>(std::floor(x)), iy = static_cast<int>(std::floor(y));
    auto weights = [](float f, float* w) {
        float f2 = f * f, f3 = f2 * f;
        w[0] = 0.5f * (-f3 + 2 * f2 - f);
        w[1] = 0.5f * (3 * f3 - 5 * f2 + 2);
        w[2] = 0.5f * (-3 * f3 + 4 * f2 + f);
        w[3] = 0.5f * (f3 - f2);
    };
    float wx[4], wy[4];
    weights(x - ix, wx);
    weights(y - iy, wy);
    float sum = 0;
    for (int j = 0; j < 4; ++j)
        for (int i = 0; i < 4; ++i) {
            int xx = std::min(W - 1, std::max(0, ix - 1 + i)), yy = std::min(H - 1, std::max(0, iy - 1 + j));
            sum += wx[i] * wy[j] * img[yy * W + xx];
        }
    return sum;
}

/** How sharp frame [k] is at scene row [y]: 1 inside its band, fading out over 16 rows past it. */
float sharpness(int k, float y) {
    float top = k * H / 3.0f, bottom = (k + 1) * H / 3.0f;
    float outside = std::fmax(top - y, y - bottom);
    return std::fmin(1.0f, std::fmax(0.0f, 1.0f - outside / 16.0f));
}

}  // namespace

int main() {
    std::vector<float> scene = makeScene();
    std::vector<float> soft = boxBlur(boxBlur(scene, 4), 4);
    const float cx = (W - 1) / 2.0f, cy = (H - 1) / 2.0f;
    // Scene to frame: frame 1 is the reference.
    Similarity truth[3] = {{0.985f, 0.0f, -3.0f, 2.0f}, {1, 0, 0, 0}, {1.02f, 0.004f, 4.5f, -2.5f}};

    std::vector<std::vector<uint8_t>> frames(3, std::vector<uint8_t>(W * H * 4));
    for (int k = 0; k < 3; ++k) {
        const Similarity& t = truth[k];
        float det = t.a * t.a + t.b * t.b;
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                // Back from frame pixel q to scene pixel p: p - c = inverse(z) (q - c - t).
                float qx = x - cx - t.tx, qy = y - cy - t.ty;
                float px = cx + (t.a * qx + t.b * qy) / det;
                float py = cy + (-t.b * qx + t.a * qy) / det;
                float s = sharpness(k, py);
                float v = s * sample(scene, px, py) + (1 - s) * sample(soft, px, py);
                uint8_t b = static_cast<uint8_t>(std::lround(v * 255));
                uint8_t* p = &frames[k][(y * W + x) * 4];
                p[0] = p[1] = p[2] = b;
                p[3] = 255;
            }
    }
    std::vector<HdrSource> sources(3);
    std::vector<std::vector<uint8_t>> grays(3);
    for (int k = 0; k < 3; ++k) {
        sources[k].pixels = frames[k].data();
        sources[k].width = W;
        sources[k].height = H;
        sources[k].stride = W * 4;
        grays[k] = grayOf(sources[k]);
    }

    // Each frame against the reference, as the app chains neighbours.
    Similarity found[3];
    found[1] = Similarity();
    bool ok0 = estimateSimilarity(grays[1], grays[0], W, H, &found[0]);
    bool ok2 = estimateSimilarity(grays[1], grays[2], W, H, &found[2]);
    check(ok0 && ok2, "both frames line up");
    for (int k : {0, 2}) {
        // Error at the image corners, in pixels.
        float worst = 0;
        for (float dx : {-cx, cx})
            for (float dy : {-cy, cy}) {
                float ex = (found[k].a - truth[k].a) * dx - (found[k].b - truth[k].b) * dy + found[k].tx - truth[k].tx;
                float ey = (found[k].b - truth[k].b) * dx + (found[k].a - truth[k].a) * dy + found[k].ty - truth[k].ty;
                worst = std::fmax(worst, std::hypot(ex, ey));
            }
        std::printf("     frame %d: a=%.4f b=%.4f t=(%.2f, %.2f), corner error %.2f px\n", k, found[k].a, found[k].b,
                    found[k].tx, found[k].ty, worst);
        check(worst < 0.5f, "alignment within half a pixel at the corners");
    }

    // Merge a margin inside every frame.
    const int m = 24, w = W - 2 * m, h = H - 2 * m;
    FocusFuser fuser(w, h);
    for (int k = 0; k < 3; ++k) fuser.add(sources[k], found[k], m, m);
    check(fuser.frames() == 3, "three frames added");
    std::vector<uint8_t> out(w * h * 4);
    fuser.finish(out.data(), w * 4);

    auto error = [&](auto valueAt) {
        double sum = 0;
        for (int y = 0; y < h; ++y)
            for (int x = 0; x < w; ++x) {
                double d = valueAt(x, y) - scene[(y + m) * W + x + m];
                sum += d * d;
            }
        return std::sqrt(sum / (w * h));
    };
    double merged = error([&](int x, int y) { return out[(y * w + x) * 4] / 255.0; });
    double bestSingle = 1e9;
    for (int k = 0; k < 3; ++k) {
        double e = error([&](int x, int y) {
            const Similarity& t = truth[k];
            float dx = x + m - cx, dy = y + m - cy;
            float qx = cx + t.a * dx - t.b * dy + t.tx, qy = cy + t.b * dx + t.a * dy + t.ty;
            int xi = static_cast<int>(std::lround(qx)), yi = static_cast<int>(std::lround(qy));
            xi = std::min(W - 1, std::max(0, xi));
            yi = std::min(H - 1, std::max(0, yi));
            return frames[k][(yi * W + xi) * 4] / 255.0;
        });
        bestSingle = std::fmin(bestSingle, e);
    }
    std::printf("     error against the scene: merged %.4f, best single frame %.4f\n", merged, bestSingle);
    // Fine detail kept: variance of the Laplacian, merged against the scene itself.
    auto detail = [&](auto valueAt) {
        double sum = 0, sum2 = 0;
        long n = 0;
        for (int y = 1; y < h - 1; ++y)
            for (int x = 1; x < w - 1; ++x) {
                double l = 4 * valueAt(x, y) - valueAt(x - 1, y) - valueAt(x + 1, y) - valueAt(x, y - 1) - valueAt(x, y + 1);
                sum += l;
                sum2 += l * l;
                ++n;
            }
        return sum2 / n - (sum / n) * (sum / n);
    };
    double kept = detail([&](int x, int y) { return out[(y * w + x) * 4] / 255.0; }) /
                  detail([&](int x, int y) { return static_cast<double>(scene[(y + m) * W + x + m]); });
    std::printf("     fine detail kept: %.0f%%\n", 100 * kept);
    check(kept > 0.7, "the merge keeps most of the fine detail");
    check(merged < 0.6 * bestSingle, "the merge is sharper than any frame");
    bool opaque = true;
    for (int i = 3; i < w * h * 4; i += 4) opaque &= out[i] == 255;
    check(opaque, "the merge is opaque");

    // A blank frame has nothing to line up.
    std::vector<uint8_t> flat(W * H, 128);
    Similarity none;
    check(!estimateSimilarity(flat, flat, W, H, &none), "a frame without detail is refused");

    std::printf(failures ? "%d failure(s)\n" : "all ok\n", failures);
    return failures ? 1 : 0;
}
