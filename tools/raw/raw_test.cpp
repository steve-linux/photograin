// SPDX-License-Identifier: GPL-3.0-or-later
// Host test of the RAW development additions: DNG opcodes (lens shading, vignetting, distortion)
// and the DNG writer, end to end through LibRaw. Build and run with tools/raw/run_test.sh.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

#include "dng_opcodes.h"
#include "dng_writer.h"
#include "hdr_radiance.h"
#include "lens_undistort.h"
#include "raw_decoder.h"

using namespace photograin;

namespace {

int failures = 0;

void check(bool ok, const char* what, double value = NAN) {
    std::printf("%s %s", ok ? "ok  " : "FAIL", what);
    if (!std::isnan(value)) std::printf(" (%.4f)", value);
    std::printf("\n");
    if (!ok) ++failures;
}

/** Big-endian opcode list builder, as the DNG specification lays them out. */
struct OpcodeList {
    std::vector<uint8_t> body;
    uint32_t count = 0;

    static void u32(std::vector<uint8_t>& b, uint32_t v) {
        for (int i = 3; i >= 0; --i) b.push_back(static_cast<uint8_t>(v >> (8 * i)));
    }
    static void f64(std::vector<uint8_t>& b, double v) {
        uint64_t bits;
        std::memcpy(&bits, &v, 8);
        u32(b, static_cast<uint32_t>(bits >> 32));
        u32(b, static_cast<uint32_t>(bits));
    }
    static void f32(std::vector<uint8_t>& b, float v) {
        uint32_t bits;
        std::memcpy(&bits, &v, 4);
        u32(b, bits);
    }
    void add(uint32_t id, const std::vector<uint8_t>& params) {
        u32(body, id);
        u32(body, 0x01030000);  // version 1.3.0.0
        u32(body, 0);
        u32(body, static_cast<uint32_t>(params.size()));
        body.insert(body.end(), params.begin(), params.end());
        ++count;
    }
    std::vector<uint8_t> bytes() const {
        std::vector<uint8_t> b;
        u32(b, count);
        b.insert(b.end(), body.begin(), body.end());
        return b;
    }
};

constexpr int W = 600, H = 400;
constexpr double kShade = 0.8;  // the "lens" darkens by 1 / (1 + kShade r^2)

double radius2(double row, double col) {
    const double norm2 = (H / 2.0) * (H / 2.0) + (W / 2.0) * (W / 2.0);
    return ((row - H / 2.0) * (row - H / 2.0) + (col - W / 2.0) * (col - W / 2.0)) / norm2;
}

/** A flat gray scene seen through a lens that darkens the corners, as an RGGB mosaic. */
DngImage shadedMosaic() {
    DngImage im;
    im.width = W;
    im.height = H;
    im.samples = 1;
    im.black = 256;
    im.white = 16383;
    im.make = "Test";
    im.model = "Phone";
    im.data16.resize(size_t(W) * H);
    for (int y = 0; y < H; ++y) {
        for (int x = 0; x < W; ++x) {
            const double level = 4000 / (1 + kShade * radius2(y, x));
            im.data16[size_t(y) * W + x] = static_cast<uint16_t>(im.black + level);
        }
    }
    return im;
}

/** Four gain maps, one per Bayer phase, as Android's DngCreator writes them. */
std::vector<uint8_t> gainMaps() {
    OpcodeList list;
    const int pv = 13, ph = 17;
    for (int phase = 0; phase < 4; ++phase) {
        std::vector<uint8_t> p;
        OpcodeList::u32(p, phase / 2);  // top
        OpcodeList::u32(p, phase % 2);  // left
        OpcodeList::u32(p, H);
        OpcodeList::u32(p, W);
        OpcodeList::u32(p, 0);  // plane
        OpcodeList::u32(p, 1);  // planes
        OpcodeList::u32(p, 2);  // row pitch
        OpcodeList::u32(p, 2);  // col pitch
        OpcodeList::u32(p, pv);
        OpcodeList::u32(p, ph);
        OpcodeList::f64(p, 1.0 / (pv - 1));
        OpcodeList::f64(p, 1.0 / (ph - 1));
        OpcodeList::f64(p, 0);
        OpcodeList::f64(p, 0);
        OpcodeList::u32(p, 1);
        for (int v = 0; v < pv; ++v) {
            for (int h = 0; h < ph; ++h) {
                OpcodeList::f32(p, static_cast<float>(1 + kShade * radius2(v * double(H) / (pv - 1), h * double(W) / (ph - 1))));
            }
        }
        list.add(9, p);
    }
    return list.bytes();
}

std::vector<uint8_t> vignetteRadial() {
    OpcodeList list;
    std::vector<uint8_t> p;
    OpcodeList::f64(p, kShade);
    for (int i = 0; i < 4; ++i) OpcodeList::f64(p, 0);
    OpcodeList::f64(p, 0.5);
    OpcodeList::f64(p, 0.5);
    list.add(3, p);
    return list.bytes();
}

std::vector<uint8_t> warp(double k1) {
    OpcodeList list;
    std::vector<uint8_t> p;
    OpcodeList::u32(p, 1);
    OpcodeList::f64(p, 1);
    OpcodeList::f64(p, k1);
    for (int i = 0; i < 4; ++i) OpcodeList::f64(p, 0);
    OpcodeList::f64(p, 0.5);
    OpcodeList::f64(p, 0.5);
    list.add(1, p);
    return list.bytes();
}

struct Developed {
    int width = 0, height = 0;
    std::vector<uint16_t> rgba;  // half floats
    bool correctsLens = false;
};

float half(uint16_t h) {
    const int e = (h >> 10) & 31, m = h & 1023;
    if (e == 0) return std::ldexp(float(m), -24);
    return std::ldexp(float(m + 1024), e - 25);
}

bool develop(const std::string& path, Developed* out, const DevelopOptions& options = DevelopOptions()) {
    RawDecoder decoder;
    if (decoder.openFile(path.c_str()) != 0) return false;
    RawInfo info;
    if (decoder.probe(&info) != 0) return false;
    out->correctsLens = info.correctsLens;
    RawDecoder dev;
    if (dev.openFile(path.c_str()) != 0 || dev.develop(false, false, options) != 0) return false;
    out->width = dev.developedWidth();
    out->height = dev.developedHeight();
    out->rgba.resize(size_t(out->width) * out->height * 4);
    dev.copyRgbaHalf(out->rgba.data(), size_t(out->width) * 8);
    return true;
}

/** Mean green of a 20 x 20 patch centered at (x, y). */
double patch(const Developed& d, int x, int y) {
    double sum = 0;
    int n = 0;
    for (int yy = y - 10; yy < y + 10; ++yy) {
        for (int xx = x - 10; xx < x + 10; ++xx) {
            sum += half(d.rgba[(size_t(yy) * d.width + xx) * 4 + 1]);
            ++n;
        }
    }
    return sum / n;
}

double cornerRatio(const Developed& d) {
    return patch(d, 24, 24) / patch(d, d.width / 2, d.height / 2);
}

std::string temp(const char* name) { return std::string("/tmp/photograin_raw_test_") + name + ".dng"; }

void testShading() {
    DngImage plain = shadedMosaic();
    Developed d;
    check(writeDng(temp("plain").c_str(), plain), "writes a Bayer DNG");
    check(develop(temp("plain"), &d), "LibRaw develops the written DNG");
    check(d.width == W && d.height == H, "developed size matches");
    const double before = cornerRatio(d);
    check(before < 0.85, "without opcodes the corners stay dark", before);

    DngImage shaded = shadedMosaic();
    shaded.opcodeList2 = gainMaps();
    writeDng(temp("gainmap").c_str(), shaded);
    check(develop(temp("gainmap"), &d), "develops a DNG with gain maps");
    const double gain = cornerRatio(d);
    check(std::fabs(gain - 1) < 0.03, "OpcodeList2 gain maps even out the corners", gain);
    check(!d.correctsLens, "gain maps alone do not count as distortion correction");

    DngImage vig = shadedMosaic();
    vig.opcodeList3 = vignetteRadial();
    writeDng(temp("vignette").c_str(), vig);
    check(develop(temp("vignette"), &d), "develops a DNG with FixVignetteRadial");
    const double radial = cornerRatio(d);
    check(std::fabs(radial - 1) < 0.03, "FixVignetteRadial evens out the corners", radial);
}

void testWarp() {
    // A bright dot off center; a warp with f(r) = 1 + k r^2 reads it from farther out.
    const int w = 200, h = 100, colors = 3;
    std::vector<uint16_t> img(size_t(w) * h * colors, 0);
    const int sx = 180, sy = 90;
    for (int c = 0; c < colors; ++c) img[(size_t(sy) * w + sx) * colors + c] = 60000;
    DngOpcodes ops;
    const std::vector<uint8_t> list = warp(0.1);
    check(ops.parse(list.data(), list.size(), 3), "parses WarpRectilinear");
    check(ops.correctsDistortion(), "WarpRectilinear counts as distortion correction");
    applyWarps(ops, img.data(), w, h, colors);
    // Find where the dot went.
    int bx = -1, by = -1;
    uint16_t best = 0;
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            if (img[(size_t(y) * w + x) * colors] > best) {
                best = img[(size_t(y) * w + x) * colors];
                bx = x;
                by = y;
            }
        }
    }
    // Solve (x - c) * (1 + k r^2) = (sx - c) for the expected output position.
    const double cx = w / 2.0, cy = h / 2.0, norm = std::hypot(cx, cy);
    double ex = sx, ey = sy;
    for (int i = 0; i < 50; ++i) {
        const double r2 = ((ex - cx) * (ex - cx) + (ey - cy) * (ey - cy)) / (norm * norm);
        ex = cx + (sx - cx) / (1 + 0.1 * r2);
        ey = cy + (sy - cy) / (1 + 0.1 * r2);
    }
    check(std::abs(bx - ex) <= 1 && std::abs(by - ey) <= 1, "the warp moves a point where the specification says",
          std::hypot(bx - ex, by - ey));

    DngImage im = shadedMosaic();
    im.opcodeList3 = warp(0.05);
    writeDng(temp("warp").c_str(), im);
    Developed d;
    check(develop(temp("warp"), &d), "develops a DNG with WarpRectilinear");
    check(d.correctsLens, "probe reports that the DNG corrects its own lens");
}

void testMalformed() {
    std::vector<uint8_t> list = gainMaps();
    DngOpcodes ops;
    check(!ops.parse(list.data(), list.size() / 2, 2), "rejects a truncated opcode list");
    std::vector<uint8_t> huge = {0, 0, 0, 1, 0, 0, 0, 9, 0, 0, 0, 0, 0xff, 0xff, 0xff, 0xff};
    DngOpcodes ops2;
    check(!ops2.parse(huge.data(), huge.size(), 2), "rejects an opcode larger than its list");
    std::vector<uint8_t> unknown;
    OpcodeList u;
    u.add(14, {1, 2, 3, 4});  // DeltaPerRow: not applied, skipped
    unknown = u.bytes();
    DngOpcodes ops3;
    check(ops3.parse(unknown.data(), unknown.size(), 2) && ops3.empty(), "skips opcodes it does not apply");
}

void testFloatDng() {
    // Linear RGB floats above 1, as an HDR merge produces.
    DngImage im;
    im.width = 64;
    im.height = 48;
    im.samples = 3;
    im.dataFloat.resize(size_t(im.width) * im.height * 3);
    for (int y = 0; y < im.height; ++y) {
        for (int x = 0; x < im.width; ++x) {
            const float v = x < im.width / 2 ? 0.25f : 4.0f;
            for (int c = 0; c < 3; ++c) im.dataFloat[(size_t(y) * im.width + x) * 3 + c] = v;
        }
    }
    im.white = 1;
    const std::vector<uint8_t> bytes = encodeDng(im);
    check(!bytes.empty(), "encodes a floating point linear DNG");
    check(bytes.size() > im.dataFloat.size() * 4, "the file holds every sample");
    check(writeDng(temp("float").c_str(), im), "writes a floating point DNG");
    RawDecoder decoder;
    check(decoder.openFile(temp("float").c_str()) == 0, "LibRaw opens the floating point DNG");
}

void testLinearDng() {
    // 16-bit linear Display P3, as a panorama of RAW shots is saved: a dark and a bright half.
    DngImage im;
    im.width = 64;
    im.height = 48;
    im.samples = 3;
    im.data16.resize(size_t(im.width) * im.height * 3);
    for (int y = 0; y < im.height; ++y)
        for (int x = 0; x < im.width; ++x)
            for (int c = 0; c < 3; ++c) im.data16[(size_t(y) * im.width + x) * 3 + c] = x < im.width / 2 ? 8192 : 32768;
    std::copy(kXyzToDisplayP3, kXyzToDisplayP3 + 9, im.colorMatrix);
    check(writeDng(temp("linear16").c_str(), im), "writes a 16-bit linear RGB DNG");
    Developed d;
    DevelopOptions o;
    o.linear = true;
    check(develop(temp("linear16"), &d, o) && d.width == im.width, "LibRaw develops the linear RGB DNG");
    const double ratio = patch(d, 48, 24) / patch(d, 14, 24);
    check(std::fabs(ratio - 4) < 0.2, "and keeps it linear (bright half four times the dark)", ratio);
}

/** A sharp, colorful test scene: rings of rising frequency plus colored stripes, linear 0..1. */
void scene(int w, int h, std::vector<float>* rgb) {
    rgb->resize(size_t(w) * h * 3);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const double dx = x - w / 2.0, dy = y - h / 2.0;
            const double rings = 0.5 + 0.5 * std::cos((dx * dx + dy * dy) / 900.0);
            const int band = (x / 7 + y / 11) % 3;
            float* p = &(*rgb)[(size_t(y) * w + x) * 3];
            for (int c = 0; c < 3; ++c) p[c] = static_cast<float>(0.1 + 0.6 * rings * (c == band ? 1.0 : 0.45));
        }
    }
}

double psnr(const Developed& a, const Developed& b) {
    double sum = 0;
    size_t n = 0;
    // Leave out a border, where every method guesses.
    for (int y = 8; y < a.height - 8; ++y) {
        for (int x = 8; x < a.width - 8; ++x) {
            for (int c = 0; c < 3; ++c) {
                const double d = half(a.rgba[(size_t(y) * a.width + x) * 4 + c]) - half(b.rgba[(size_t(y) * b.width + x) * 4 + c]);
                sum += d * d;
                ++n;
            }
        }
    }
    return 10 * std::log10(1.0 / (sum / n));
}

void testDemosaic() {
    const int w = 320, h = 600;  // several strips
    std::vector<float> rgb;
    scene(w, h, &rgb);
    // The truth, as linear RGB that LibRaw develops without demosaicing.
    DngImage truth;
    truth.width = w;
    truth.height = h;
    truth.samples = 3;
    truth.data16.resize(rgb.size());
    for (size_t i = 0; i < rgb.size(); ++i) truth.data16[i] = static_cast<uint16_t>(rgb[i] * 60000);
    writeDng(temp("truth").c_str(), truth);
    DngImage mosaic = truth;
    mosaic.samples = 1;
    mosaic.data16.assign(size_t(w) * h, 0);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const int c = mosaic.cfa[(y & 1) * 2 + (x & 1)];
            mosaic.data16[size_t(y) * w + x] = truth.data16[(size_t(y) * w + x) * 3 + c];
        }
    }
    writeDng(temp("mosaic").c_str(), mosaic);
    Developed reference, ahd, rcd, amaze;
    DevelopOptions o;
    o.reconstructHighlights = false;
    check(develop(temp("truth"), &reference, o), "develops the linear reference");
    o.demosaic = Demosaic::AHD;
    check(develop(temp("mosaic"), &ahd, o), "develops with AHD");
    o.demosaic = Demosaic::RCD;
    check(develop(temp("mosaic"), &rcd, o), "develops with RCD");
    o.demosaic = Demosaic::AMAZE;
    check(develop(temp("mosaic"), &amaze, o), "develops with AMaZE");
    const double pAhd = psnr(reference, ahd), pRcd = psnr(reference, rcd), pAmaze = psnr(reference, amaze);
    std::printf("     PSNR against the truth: AHD %.2f dB, RCD %.2f dB, AMaZE %.2f dB\n", pAhd, pRcd, pAmaze);
    check(pRcd > pAhd, "RCD is closer to the truth than AHD", pRcd - pAhd);
    check(pAmaze > pAhd, "AMaZE is closer to the truth than AHD", pAmaze - pAhd);
    // Strips: a tall image goes through several, and must show no seams.
    check(pRcd > 30, "RCD result is sound", pRcd);
}

void testHighlights() {
    // A neutral gradient overexposed on the right, under a white balance where green clips first.
    const int w = 400, h = 200;
    DngImage im;
    im.width = w;
    im.height = h;
    im.samples = 1;
    im.white = 16383;
    im.asShotNeutral[0] = 0.5;
    im.asShotNeutral[1] = 1;
    im.asShotNeutral[2] = 0.7;
    im.data16.resize(size_t(w) * h);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const double level = 3.0 * x / w;  // up to 3x the clip level
            const int c = im.cfa[(y & 1) * 2 + (x & 1)];
            const double v = level * im.asShotNeutral[c] * 16383;
            im.data16[size_t(y) * w + x] = static_cast<uint16_t>(std::min(v, 16383.0));
        }
    }
    writeDng(temp("highlights").c_str(), im);
    auto tint = [](const Developed& d) {
        // Largest channel spread in the overexposed band, relative to its brightness.
        double worst = 0;
        for (int x = d.width / 3 + 4; x < d.width * 2 / 3; x += 3) {
            const size_t i = (size_t(d.height / 2) * d.width + x) * 4;
            const double r = half(d.rgba[i]), g = half(d.rgba[i + 1]), b = half(d.rgba[i + 2]);
            const double m = std::max({r, g, b, 1e-6});
            worst = std::max(worst, (m - std::min({r, g, b})) / m);
        }
        return worst;
    };
    Developed rebuilt, blended;
    DevelopOptions o;
    check(develop(temp("highlights"), &rebuilt, o), "develops with highlight reconstruction");
    o.reconstructHighlights = false;
    check(develop(temp("highlights"), &blended, o), "develops with highlight blending");
    if (std::getenv("RAW_TEST_VERBOSE")) {
        for (int x = 0; x < w; x += 25) {
            const size_t i = (size_t(h / 2) * w + x) * 4;
            std::printf("     x=%d rebuilt %.3f %.3f %.3f blended %.3f %.3f %.3f\n", x, half(rebuilt.rgba[i]),
                        half(rebuilt.rgba[i + 1]), half(rebuilt.rgba[i + 2]), half(blended.rgba[i]),
                        half(blended.rgba[i + 1]), half(blended.rgba[i + 2]));
        }
    }
    const double tr = tint(rebuilt), tb = tint(blended);
    std::printf("     tint in the clipped band: reconstruction %.3f, blend %.3f\n", tr, tb);
    check(tr < 0.1, "reconstructed highlights stay neutral", tr);
    auto at = [&](const Developed& d, int x) { return half(d.rgba[(size_t(h / 2) * w + x) * 4 + 1]); };
    // Past x = 133 green is clipped; red and blue still carry the gradient.
    check(at(rebuilt, 250) - at(rebuilt, 150) > 0.1, "reconstruction keeps the gradient where green clipped",
          at(rebuilt, 250) - at(rebuilt, 150));
    check(at(rebuilt, 300) > at(blended, 300) + 0.05, "reconstruction keeps more highlight range than blending",
          at(rebuilt, 300) - at(blended, 300));
}

/** The largest channel spread along a row through the sun, relative to its brightness, up to [reach] pixels from its center. */
double sunTint(const Developed& d, int cx, int cy, int reach) {
    double worst = 0;
    for (int x = cx; x < cx + reach; x += 2) {
        const size_t i = (size_t(cy) * d.width + x) * 4;
        const double r = half(d.rgba[i]), g = half(d.rgba[i + 1]), b = half(d.rgba[i + 2]);
        const double m = std::max({r, g, b, 1e-6});
        worst = std::max(worst, (m - std::min({r, g, b})) / m);
    }
    return worst;
}

/**
 * The sun in a phone's DNG, in its white balance: every channel clips on the disc and only green
 * in the clouds around, as in an iPhone 6s Plus shot against the light. With [clouds] false, the
 * sun stands alone on a dark sky. With [leaves], a far corner has bright and dark pixels side by
 * side, next to which demosaicing overshoots the clip level.
 */
DngImage sun(bool clouds, bool shading, bool leaves = false) {
    const int w = 900, h = 600;
    DngImage im;
    im.width = w;
    im.height = h;
    im.samples = 1;
    im.black = 528;
    im.white = 4095;
    im.asShotNeutral[0] = 0.4636;
    im.asShotNeutral[1] = 1;
    im.asShotNeutral[2] = 0.6048;
    im.data16.resize(size_t(w) * h);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const double d = std::hypot(x - 450.0, y - 150.0);
            double level = clouds ? 0.8 + 0.85 * std::exp(-d / 260) + 0.05 * std::sin(x / 23.0) * std::sin(y / 17.0) : 0.15;
            if (d < 26) level = 8;
            if (leaves && x > 800 && y > 500) level = (x * 7 + y * 13) % 61 < 20 ? 0.05 : 1.6;
            const int c = im.cfa[(y & 1) * 2 + (x & 1)];
            im.data16[size_t(y) * w + x] = static_cast<uint16_t>(528 + std::min(level * im.asShotNeutral[c] * 3567, 3567.0));
        }
    }
    if (shading) im.opcodeList3 = vignetteRadial();
    return im;
}

void testSun() {
    for (const bool rebuild : {true, false}) {
        DevelopOptions o;
        o.reconstructHighlights = rebuild;
        Developed d;
        writeDng(temp("sun").c_str(), sun(true, true));
        check(develop(temp("sun"), &d, o), "develops a sun under a lens correction");
        check(sunTint(d, 450, 150, 300) < 0.04, rebuild ? "the rebuilt sun and its clouds are not magenta" : "nor are the blended ones",
              sunTint(d, 450, 150, 300));
        writeDng(temp("sun").c_str(), sun(true, false, true));
        check(develop(temp("sun"), &d, o), "develops a sun and fine detail");
        check(sunTint(d, 450, 150, 300) < 0.04, "detail elsewhere does not bring the magenta back", sunTint(d, 450, 150, 300));
        writeDng(temp("sun").c_str(), sun(false, false));
        check(develop(temp("sun"), &d, o), "develops a sun on a dark sky");
        check(sunTint(d, 450, 150, 22) < 0.04, "where there is no color to learn from it is white", sunTint(d, 450, 150, 22));
    }
}

void testUndistort() {
    // 8-bit RGBA with a bright dot; identity leaves it alone, barrel correction moves it outward.
    const int w = 120, h = 80;
    std::vector<uint8_t> img(size_t(w) * h * 4, 20);
    auto put = [&](int x, int y) { for (int c = 0; c < 3; ++c) img[(size_t(y) * w + x) * 4 + c] = 250; };
    put(100, 60);
    std::vector<uint8_t> same = img;
    LensUndistort identity;
    check(undistort(identity, same.data(), w, h, w * 4, false), "lens correction runs");
    check(same == img, "an empty profile leaves the shot as it was");
    LensUndistort barrel;
    const double diag = std::hypot(double(w), double(h));
    barrel.axisX = 2 * w / diag;
    barrel.axisY = 2 * h / diag;
    barrel.distortion[2] = -0.1;  // reads nearer the center: what was at the dot shows farther out
    barrel.distortion[0] = 1;
    std::vector<uint8_t> out = img;
    undistort(barrel, out.data(), w, h, w * 4, false);
    int bx = 0, by = 0, best = 0;
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
        const int v = out[(size_t(y) * w + x) * 4 + 1];
        if (v > best) { best = v; bx = x; by = y; }
    }
    check(bx > 100 && by > 60, "barrel correction pushes an off-center point outward", std::hypot(bx - 100.0, by - 60.0));
    // Half floats keep their values through an identity pass.
    std::vector<uint16_t> halfImg(size_t(w) * h * 4, 0x3800);  // 0.5
    undistort(identity, halfImg.data(), w, h, w * 8, true);
    check(halfImg[(size_t(40) * w + 60) * 4] == 0x3800, "half float shots stay exact");
}

void testRadiance() {
    // A neutral gradient over nine stops, bracketed at -3, 0 and +3 EV; the sensor clips at 1.
    const int w = 360, h = 120;
    auto radiance = [&](int x) { return 0.02 * std::pow(2.0, 10.0 * x / w); };  // 0.02 .. 20
    const double exposures[3] = {0.125, 1, 8};
    std::vector<Developed> frames(3);
    for (int k = 0; k < 3; ++k) {
        DngImage im;
        im.width = w;
        im.height = h;
        im.samples = 1;
        im.white = 16383;
        im.data16.resize(size_t(w) * h);
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                im.data16[size_t(y) * w + x] = static_cast<uint16_t>(std::min(radiance(x) * exposures[k], 1.0) * 16383);
            }
        }
        const std::string path = temp(("bracket" + std::to_string(k)).c_str());
        writeDng(path.c_str(), im);
        DevelopOptions o;
        o.linear = true;
        check(develop(path, &frames[k], o), "develops a bracket linearly");
    }
    std::vector<HdrSource> sources;
    for (auto& f : frames) sources.push_back(HdrSource{f.rgba.data(), f.width, f.height, f.width * 8, true});
    HdrOptions options;
    options.align = false;
    HdrResult alignment;
    check(alignExposures(sources, options, &alignment, nullptr), "aligns the brackets");
    check(alignment.reference == 1, "the middle exposure is the reference");
    RadianceMerge plan;
    check(planRadiance(sources, alignment, true, &plan, nullptr), "plans the radiance merge");
    std::printf("     brightness against the reference: %.3f, %.3f, %.3f; peak %.2f\n", plan.ratio[0], plan.ratio[1],
                plan.ratio[2], plan.peak);
    check(std::fabs(std::log2(plan.ratio[0]) + 3) < 0.15 && std::fabs(std::log2(plan.ratio[2]) - 3) < 0.15,
          "finds the brackets three stops apart");
    const std::string out = temp("radiance");
    std::FILE* f = std::fopen(out.c_str(), "wb");
    const bool written = writeRadianceDng(f, sources, alignment, true, "Test", "Camera", 1, nullptr);
    std::fclose(f);
    check(written, "writes the HDR DNG");
    Developed merged;
    DevelopOptions o;
    o.linear = true;
    check(develop(out, &merged, o), "LibRaw develops the half float HDR DNG");
    // Across the range the merge must follow the scene: compare against x where the radiance is 1.
    auto at = [&](const Developed& d, int x) { return half(d.rgba[(size_t(h / 2) * d.width + x) * 4 + 1]); };
    const int x1 = static_cast<int>(std::lround(w * std::log2(1 / 0.02) / 10));
    double worst = 0;
    for (int x = 20; x < w - 5; x += 17) {
        if (std::getenv("RAW_TEST_VERBOSE")) std::printf("     x=%d merged %.5f ref %.5f\n", x, at(merged, x), at(frames[1], x));
        // The darkest frame clips at 8 times the reference's white: nothing is known above.
        const double expected = std::min(radiance(x), 8.0) / radiance(x1);
        const double got = at(merged, x) / at(merged, x1);
        worst = std::max(worst, std::fabs(std::log2(got / expected)));
    }
    check(worst < 0.2, "the merged DNG keeps nine stops in proportion (worst error in stops)", worst);
    check(at(frames[1], w - 10) / at(frames[1], x1) < 1.2, "while the reference alone clips above its white");
}

}  // namespace

int main() {
    testShading();
    testWarp();
    testMalformed();
    testFloatDng();
    testLinearDng();
    testDemosaic();
    testHighlights();
    testSun();
    testUndistort();
    testRadiance();
    std::printf(failures == 0 ? "\nall passed\n" : "\n%d failed\n", failures);
    return failures == 0 ? 0 : 1;
}
