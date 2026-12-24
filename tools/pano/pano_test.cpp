// SPDX-License-Identifier: GPL-3.0-or-later
// Host test of the portable panorama stitcher (app/src/main/cpp/pano_stitch.cpp): synthetic shots
// of a textured world taken by turning a camera, checked against the world they came from.
//   g++ -O2 -std=c++17 -pthread -I../../app/src/main/cpp pano_test.cpp ../../app/src/main/cpp/pano_stitch.cpp
//       ../../app/src/main/cpp/pano_dng.cpp ../../app/src/main/cpp/dng_writer.cpp -o pano_test && ./pano_test
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <vector>

#include "pano_dng.h"
#include "pano_stitch.h"

using namespace photograin;

namespace {
int failures = 0;
void check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) ++failures;
}

constexpr double PI = 3.14159265358979323846;
const int EW = 4096, EH = 2048;  // the world as an equirectangular map

/** A world of random colored rectangles of many sizes over smooth color, like a busy scene. */
std::vector<float> makeWorld(unsigned seed) {
    std::vector<float> t(static_cast<size_t>(EW) * EH * 3);
    for (int y = 0; y < EH; ++y)
        for (int x = 0; x < EW; ++x) {
            float* p = &t[(static_cast<size_t>(y) * EW + x) * 3];
            p[0] = 0.45f + 0.15f * std::sin(x * 0.004f);
            p[1] = 0.5f + 0.1f * std::cos(y * 0.006f);
            p[2] = 0.5f + 0.12f * std::sin((x + y) * 0.003f);
        }
    auto rnd = [&] { seed = seed * 1103515245u + 12345u; return (seed >> 8) % 100000 / 100000.0f; };
    for (int i = 0; i < 26000; ++i) {
        int w = 3 + static_cast<int>(rnd() * rnd() * 70), h = 3 + static_cast<int>(rnd() * rnd() * 70);
        int x0 = static_cast<int>(rnd() * EW), y0 = static_cast<int>(rnd() * EH);
        float c[3] = {rnd(), rnd(), rnd()};
        for (int y = y0; y < std::min(EH, y0 + h); ++y)
            for (int x = x0; x < x0 + w; ++x) {
                float* p = &t[(static_cast<size_t>(y) * EW + (x % EW)) * 3];
                for (int k = 0; k < 3; ++k) p[k] = 0.15f + 0.7f * c[k];
            }
    }
    return t;
}

/** The world's color in direction [r] (x right, y down, z ahead). */
void worldColor(const std::vector<float>& world, const double r[3], float* rgb) {
    double lon = std::atan2(r[0], r[2]), lat = std::atan2(r[1], std::hypot(r[0], r[2]));
    double fx = (lon / (2 * PI) + 0.5) * EW - 0.5, fy = (lat / PI + 0.5) * EH - 0.5;
    int x0 = static_cast<int>(std::floor(fx)), y0 = static_cast<int>(std::floor(fy));
    double ax = fx - x0, ay = fy - y0;
    for (int c = 0; c < 3; ++c) {
        auto at = [&](int x, int y) {
            x = ((x % EW) + EW) % EW;
            y = std::min(EH - 1, std::max(0, y));
            return world[(static_cast<size_t>(y) * EW + x) * 3 + c];
        };
        rgb[c] = static_cast<float>((at(x0, y0) * (1 - ax) + at(x0 + 1, y0) * ax) * (1 - ay) +
                                    (at(x0, y0 + 1) * (1 - ax) + at(x0 + 1, y0 + 1) * ax) * ay);
    }
}

const int FW = 800, FH = 600;
const double FOCAL = 0.75;  // of the width: a phone's 26 mm

struct Shot {
    double rotation[9];  // world to camera
    std::vector<uint8_t> pixels;
    PanoSource source() const {
        PanoSource s;
        s.pixels = pixels.data();
        s.width = FW;
        s.height = FH;
        s.stride = FW * 4;
        return s;
    }
};

void mul(const double a[9], const double b[9], double out[9]) {
    double r[9];
    for (int i = 0; i < 3; ++i)
        for (int j = 0; j < 3; ++j) r[3 * i + j] = a[3 * i] * b[j] + a[3 * i + 1] * b[3 + j] + a[3 * i + 2] * b[6 + j];
    for (int i = 0; i < 9; ++i) out[i] = r[i];
}

void transpose(const double a[9], double out[9]) {
    double r[9] = {a[0], a[3], a[6], a[1], a[4], a[7], a[2], a[5], a[8]};
    for (int i = 0; i < 9; ++i) out[i] = r[i];
}

/** Camera turned [yaw] right, [pitch] up and [roll] clockwise, in degrees. */
Shot shoot(const std::vector<float>& world, double yaw, double pitch, double roll, float exposure = 1.0f) {
    Shot s;
    double y[3] = {0, 1, 0}, x[3] = {1, 0, 0}, z[3] = {0, 0, 1};
    double ry[9], rp[9], rr[9];
    pano::axisAngle(y, -yaw * PI / 180, ry);
    pano::axisAngle(x, pitch * PI / 180, rp);
    pano::axisAngle(z, roll * PI / 180, rr);
    double t[9];
    mul(rp, ry, t);
    mul(rr, t, s.rotation);
    double back[9];
    transpose(s.rotation, back);
    s.pixels.resize(static_cast<size_t>(FW) * FH * 4);
    double f = FOCAL * FW;
    for (int py = 0; py < FH; ++py)
        for (int px = 0; px < FW; ++px) {
            double c[3] = {px + 0.5 - FW / 2.0, py + 0.5 - FH / 2.0, f};
            double r[3] = {back[0] * c[0] + back[1] * c[1] + back[2] * c[2], back[3] * c[0] + back[4] * c[1] + back[5] * c[2],
                           back[6] * c[0] + back[7] * c[1] + back[8] * c[2]};
            float rgb[3];
            worldColor(world, r, rgb);
            uint8_t* p = &s.pixels[(static_cast<size_t>(py) * FW + px) * 4];
            for (int k = 0; k < 3; ++k) p[k] = static_cast<uint8_t>(std::lround(std::min(1.0f, rgb[k] * exposure) * 255));
            p[3] = 255;
        }
    return s;
}

std::vector<PanoSource> sourcesOf(const std::vector<Shot>& shots) {
    std::vector<PanoSource> v;
    for (const auto& s : shots) v.push_back(s.source());
    return v;
}

/** Largest angle between the found and true rotations relative to shot 0. */
double rotationError(const std::vector<Shot>& shots, const PanoAlignment& a) {
    double worst = 0;
    for (size_t i = 1; i < shots.size(); ++i) {
        if (!a.cameras[i].used || !a.cameras[0].used) continue;
        double trueRel[9], foundRel[9], t[9];
        transpose(shots[0].rotation, t);
        mul(shots[i].rotation, t, trueRel);
        transpose(a.cameras[0].rotation, t);
        mul(a.cameras[i].rotation, t, foundRel);
        worst = std::fmax(worst, pano::rotationDistance(trueRel, foundRel));
    }
    return worst;
}

/** Mean absolute difference (0..1) between the stitched panorama and the world it shows. */
double stitchError(const std::vector<float>& world, const std::vector<Shot>& shots, const PanoAlignment& a,
                   const PanoLayout& layout, const std::vector<uint8_t>& out, double* coverage) {
    int ref = a.reference;
    // Panorama directions to world directions: through the reference shot's own frame.
    double toWorld[9], t[9];
    transpose(shots[ref].rotation, t);
    mul(t, a.cameras[ref].rotation, toWorld);
    double fpx = a.focal * layout.frameWidth;
    double sum = 0;
    long n = 0;
    for (int y = 2; y < layout.height - 2; y += 3)
        for (int x = 2; x < layout.width - 2; x += 3) {
            double u = (x + layout.x + 0.5) / fpx, v = (y + layout.y + 0.5) / fpx;
            double d[3];
            if (layout.projection == PanoProjection::SPHERICAL) {
                d[0] = std::sin(u) * std::cos(v); d[1] = std::sin(v); d[2] = std::cos(u) * std::cos(v);
            } else if (layout.projection == PanoProjection::CYLINDRICAL) {
                d[0] = std::sin(u); d[1] = v; d[2] = std::cos(u);
            } else {
                d[0] = u; d[1] = v; d[2] = 1;
            }
            double r[3] = {toWorld[0] * d[0] + toWorld[1] * d[1] + toWorld[2] * d[2],
                           toWorld[3] * d[0] + toWorld[4] * d[1] + toWorld[5] * d[2],
                           toWorld[6] * d[0] + toWorld[7] * d[1] + toWorld[8] * d[2]};
            float rgb[3];
            worldColor(world, r, rgb);
            const uint8_t* p = &out[(static_cast<size_t>(y) * layout.width + x) * 4];
            for (int c = 0; c < 3; ++c) sum += std::fabs(p[c] / 255.0 - rgb[c]);
            n += 3;
        }
    *coverage = n;
    return sum / std::max(1L, n);
}

std::vector<uint8_t> blendAll(const std::vector<Shot>& shots, const PanoAlignment& a, const PanoLayout& layout) {
    PanoBlender blender(a, layout);
    for (size_t i = 0; i < shots.size(); ++i) blender.add(static_cast<int>(i), shots[i].source(), nullptr);
    std::vector<uint8_t> out(static_cast<size_t>(layout.width) * layout.height * 4);
    blender.finish(out.data(), layout.width * 4, nullptr);
    return out;
}

/** The panorama as a 16-bit DNG: the pixels the file ends with, RGB. */
std::vector<uint16_t> blendDng(const std::vector<Shot>& shots, const PanoAlignment& a, const PanoLayout& layout) {
    PanoBlender blender(a, layout);
    for (size_t i = 0; i < shots.size(); ++i) blender.add(static_cast<int>(i), shots[i].source(), nullptr);
    const char* path = "/tmp/photograin_pano_test.dng";
    FILE* f = std::fopen(path, "wb");
    const bool ok = writePanoramaDng(f, blender, "Test", "Camera", nullptr);
    std::fclose(f);
    if (!ok) return {};
    f = std::fopen(path, "rb");
    std::fseek(f, 0, SEEK_END);
    const long size = std::ftell(f);
    std::vector<uint16_t> pixels(static_cast<size_t>(layout.width) * layout.height * 3);
    const long bytes = static_cast<long>(pixels.size() * 2);
    if (size <= bytes || std::fseek(f, size - bytes, SEEK_SET) != 0 ||
        std::fread(pixels.data(), 2, pixels.size(), f) != pixels.size()) {
        pixels.clear();
    }
    std::fclose(f);
    return pixels;
}

void writePpm(const char* path, const std::vector<uint8_t>& rgba, int w, int h) {
    if (!std::getenv("PANO_DUMP")) return;
    FILE* f = std::fopen(path, "wb");
    std::fprintf(f, "P6\n%d %d\n255\n", w, h);
    for (size_t i = 0; i < static_cast<size_t>(w) * h; ++i) std::fwrite(&rgba[4 * i], 1, 3, f);
    std::fclose(f);
}
}  // namespace

int main() {
    std::vector<float> world = makeWorld(777);

    // A row of five handheld shots, 30 degrees apart, a little tilted and rolled.
    std::vector<Shot> row = {shoot(world, -60, 2, -1.5), shoot(world, -30, -1, 1), shoot(world, 0, 1.5, 0.5),
                             shoot(world, 30, -2, -1), shoot(world, 60, 0.5, 2, 0.75f)};
    PanoAlignment a;
    bool ok = alignPanorama(sourcesOf(row), std::vector<double>(row.size(), 0.0), &a, nullptr);
    check(ok, "aligns a row of five shots");
    int used = 0;
    for (const auto& c : a.cameras) used += c.used;
    check(used == 5, "uses every shot");
    std::printf("     focal %.4f (true %.4f), pairs %d, error %.3f\n", a.focal, FOCAL, a.pairs, a.error);
    check(std::fabs(a.focal - FOCAL) < 0.03 * FOCAL, "finds the focal length without EXIF within 3%");
    double rotErr = rotationError(row, a);
    std::printf("     worst rotation error %.3f deg\n", rotErr * 180 / PI);
    check(rotErr < 0.25 * PI / 180, "finds every rotation within a quarter degree");
    double others = (a.cameras[0].gain[1] + a.cameras[1].gain[1] + a.cameras[2].gain[1] + a.cameras[3].gain[1]) / 4;
    double ratio = a.cameras[4].gain[1] / others;
    std::printf("     gain of the darker shot vs the others %.3f (true %.3f)\n", ratio, 1 / 0.75);
    check(std::fabs(ratio - 1 / 0.75) < 0.08, "brightens the darker shot to match");

    // Level horizon: the shots' horizontal axes all lie flat in the panorama.
    double tilt = 0;
    for (const auto& c : a.cameras) tilt = std::fmax(tilt, std::fabs(c.rotation[1]));
    std::printf("     largest horizon tilt %.3f\n", tilt);
    check(tilt < std::sin(3.0 * PI / 180), "levels the horizon within the roll of the shots");

    PanoLayout sph;
    check(layoutPanorama(a, FW, FH, PanoProjection::SPHERICAL, true, &sph) && sph.cropped && !sph.tooWide,
          "lays out a cropped spherical panorama");
    std::printf("     spherical %d x %d\n", sph.width, sph.height);
    check(sph.width > 2.4 * FW && sph.width < 3.4 * FW, "spans about 187 degrees across");
    std::vector<uint8_t> out = blendAll(row, a, sph);
    writePpm("/tmp/pano_spherical.ppm", out, sph.width, sph.height);
    double samples;
    double err = stitchError(world, row, a, sph, out, &samples);
    std::printf("     spherical mean error %.4f\n", err);
    check(err < 0.035, "the spherical panorama matches the world");

    std::vector<uint16_t> dng = blendDng(row, a, sph);
    check(!dng.empty(), "writes the panorama as a 16-bit DNG");
    int worst = 0;
    for (size_t i = 0, p = 0; i < dng.size() && p < out.size(); i += 3, p += 4)
        for (int c = 0; c < 3; ++c) worst = std::max(worst, std::abs(dng[i + c] / 257 - out[p + c]));
    std::printf("     DNG against the 8-bit panorama: worst %d levels\n", worst);
    check(worst <= 1, "the DNG holds the same panorama at 16 bits");

    PanoLayout full;
    layoutPanorama(a, FW, FH, PanoProjection::SPHERICAL, false, &full);
    check(!full.cropped && full.height > sph.height && full.width >= sph.width, "uncropped is larger");
    std::vector<uint8_t> uncropped = blendAll(row, a, full);
    writePpm("/tmp/pano_full.ppm", uncropped, full.width, full.height);
    // The uncovered corners are filled: no black left.
    int black = 0;
    for (size_t i = 0; i < uncropped.size(); i += 4) black += uncropped[i] < 8 && uncropped[i + 1] < 8 && uncropped[i + 2] < 8;
    check(black == 0, "fills the uncovered edges");

    PanoLayout cyl;
    check(layoutPanorama(a, FW, FH, PanoProjection::CYLINDRICAL, true, &cyl) && cyl.cropped, "lays out a cylindrical one");
    out = blendAll(row, a, cyl);
    err = stitchError(world, row, a, cyl, out, &samples);
    std::printf("     cylindrical %d x %d, mean error %.4f\n", cyl.width, cyl.height, err);
    check(err < 0.035, "the cylindrical panorama matches the world");

    PanoLayout wide;
    layoutPanorama(a, FW, FH, PanoProjection::PERSPECTIVE, true, &wide);
    check(wide.tooWide, "perspective refuses 187 degrees");

    // Three shots fit a perspective view; with a focal length from EXIF.
    std::vector<Shot> three = {shoot(world, 100, 0, 0), shoot(world, 128, 1, 0), shoot(world, 156, -1, 0)};
    PanoAlignment b;
    alignPanorama(sourcesOf(three), {0.75, 0.75, 0.75}, &b, nullptr);
    PanoLayout per;
    check(layoutPanorama(b, FW, FH, PanoProjection::PERSPECTIVE, true, &per) && !per.tooWide && per.cropped,
          "lays out a perspective panorama of three shots");
    out = blendAll(three, b, per);
    writePpm("/tmp/pano_perspective.ppm", out, per.width, per.height);
    err = stitchError(world, three, b, per, out, &samples);
    std::printf("     perspective %d x %d, mean error %.4f\n", per.width, per.height, err);
    check(err < 0.035, "the perspective panorama matches the world");

    // A shot of somewhere else is left out.
    std::vector<float> elsewhere = makeWorld(4242);
    std::vector<Shot> mixed = {shoot(world, 0, 0, 0), shoot(elsewhere, 50, 0, 0), shoot(world, 30, 0, 0)};
    PanoAlignment c;
    alignPanorama(sourcesOf(mixed), {0, 0, 0}, &c, nullptr);
    check(c.cameras[0].used && !c.cameras[1].used && c.cameras[2].used, "leaves out a shot that overlaps nothing");

    // Two shots, two rows: a 2 x 2 grid.
    std::vector<Shot> grid = {shoot(world, -20, 18, 0), shoot(world, 20, 18, 0), shoot(world, -20, -18, 0),
                              shoot(world, 20, -18, 0)};
    PanoAlignment g;
    alignPanorama(sourcesOf(grid), {0, 0, 0, 0}, &g, nullptr);
    used = 0;
    for (const auto& cam : g.cameras) used += cam.used;
    check(used == 4 && rotationError(grid, g) < 0.3 * PI / 180, "stitches a grid of two rows");
    PanoLayout gl;
    layoutPanorama(g, FW, FH, PanoProjection::SPHERICAL, true, &gl);
    out = blendAll(grid, g, gl);
    err = stitchError(world, grid, g, gl, out, &samples);
    std::printf("     grid %d x %d, mean error %.4f\n", gl.width, gl.height, err);
    check(err < 0.035, "the grid panorama matches the world");

    // Cancelling stops at once.
    PanoAlignment cancelled;
    check(!alignPanorama(sourcesOf(row), {}, &cancelled, [](float) { return false; }), "can be cancelled");

    // Largest rectangle.
    std::vector<uint8_t> mask = {0, 1, 1, 0,
                                 1, 1, 1, 1,
                                 1, 1, 1, 0,
                                 0, 1, 1, 0};
    int rect[4];
    pano::largestRectangle(mask, 4, 4, rect);
    check(rect[0] == 1 && rect[1] == 0 && rect[2] == 2 && rect[3] == 4, "finds the largest rectangle");

    std::printf(failures ? "%d FAILED\n" : "all passed\n", failures);
    return failures ? 1 : 0;
}
