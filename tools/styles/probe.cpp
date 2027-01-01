// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the app's stylizer.cpp on the PC, for verify.py: reads w x h RGB floats (0..1) from a file
// and writes the result the same way.
//   probe style <param> <bin> <kind 0|1> <in.f32> <w> <h> <out.f32>
//   probe comic|popart|pixel|watercolor|oil <a> <b> <in.f32> <w> <h> <out.f32>
//   probe upsample <small.f32> <styled.f32> <sw> <sh> <big.f32> <w> <h> <out.f32>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "stylizer.h"

using photograin::Stylizer;

static std::vector<float> readFloats(const char* path, size_t n) {
    std::vector<float> v(n);
    FILE* f = std::fopen(path, "rb");
    if (!f || std::fread(v.data(), sizeof(float), n, f) != n) {
        std::fprintf(stderr, "cannot read %s\n", path);
        std::exit(1);
    }
    std::fclose(f);
    return v;
}

static void writeFloats(const char* path, const std::vector<float>& v) {
    FILE* f = std::fopen(path, "wb");
    std::fwrite(v.data(), sizeof(float), v.size(), f);
    std::fclose(f);
}

int main(int argc, char** argv) {
    if (argc < 2) return 2;
    const std::string mode = argv[1];
    if (mode == "style" && argc == 9) {
        const int w = std::atoi(argv[6]), h = std::atoi(argv[7]);
        std::vector<float> rgb = readFloats(argv[5], static_cast<size_t>(w) * h * 3);
        Stylizer s;
        std::string error;
        if (!s.loadFiles(argv[2], argv[3], static_cast<Stylizer::Kind>(std::atoi(argv[4])), false, &error)) {
            std::fprintf(stderr, "%s\n", error.c_str());
            return 1;
        }
        std::vector<float> out(rgb.size());
        if (!s.run(rgb.data(), w, h, out.data(), [](int d, int t) { std::fprintf(stderr, "%d/%d\n", d, t); return true; }, &error)) {
            std::fprintf(stderr, "%s\n", error.c_str());
            return 1;
        }
        writeFloats(argv[8], out);
        return 0;
    }
    if (mode == "transfer" && argc == 11) {
        // transfer <code.param> <code.bin> <transfer.param> <transfer.bin> <style.f32 256x256> <in.f32> <w> <h> <out.f32>
        const int w = std::atoi(argv[8]), h = std::atoi(argv[9]);
        std::vector<float> style = readFloats(argv[6], static_cast<size_t>(Stylizer::kCodeImage) * Stylizer::kCodeImage * 3);
        std::vector<float> rgb = readFloats(argv[7], static_cast<size_t>(w) * h * 3);
        Stylizer coder, transfer;
        std::string error;
        std::vector<float> code(Stylizer::kCodeSize), out(rgb.size());
        if (!coder.loadFiles(argv[2], argv[3], Stylizer::kStyleCode, false, &error) ||
            !coder.styleCode(style.data(), code.data(), &error) ||
            !transfer.loadFiles(argv[4], argv[5], Stylizer::kTransfer, false, &error)) {
            std::fprintf(stderr, "%s\n", error.c_str());
            return 1;
        }
        transfer.setStyleCode(code.data());
        if (!transfer.run(rgb.data(), w, h, out.data(), [](int, int) { return true; }, &error)) {
            std::fprintf(stderr, "%s\n", error.c_str());
            return 1;
        }
        writeFloats(argv[10], out);
        writeFloats((std::string(argv[10]) + ".code").c_str(), code);
        return 0;
    }
    if (argc == 8 && (mode == "comic" || mode == "popart" || mode == "pixel" || mode == "watercolor" || mode == "oil")) {
        const int w = std::atoi(argv[5]), h = std::atoi(argv[6]);
        std::vector<float> rgb = readFloats(argv[4], static_cast<size_t>(w) * h * 3);
        std::vector<float> out(rgb.size());
        const float a = std::atof(argv[2]), b = std::atof(argv[3]);
        if (mode == "comic") photograin::comicFilter(rgb.data(), w, h, out.data(), a, b);
        if (mode == "popart") photograin::popArtFilter(rgb.data(), w, h, out.data(), a, b);
        if (mode == "pixel") photograin::pixelArtFilter(rgb.data(), w, h, out.data(), a, b);
        if (mode == "watercolor") photograin::watercolorFilter(rgb.data(), w, h, out.data(), a, b);
        if (mode == "oil") photograin::oilPaintFilter(rgb.data(), w, h, out.data(), a, b);
        writeFloats(argv[7], out);
        return 0;
    }
    if (mode == "upsample" && argc == 10) {
        const int sw = std::atoi(argv[4]), sh = std::atoi(argv[5]);
        const int w = std::atoi(argv[7]), h = std::atoi(argv[8]);
        std::vector<float> small = readFloats(argv[2], static_cast<size_t>(sw) * sh * 3);
        std::vector<float> styled = readFloats(argv[3], static_cast<size_t>(sw) * sh * 3);
        std::vector<float> big = readFloats(argv[6], static_cast<size_t>(w) * h * 3);
        std::vector<float> maps(static_cast<size_t>(sw) * sh * 6);
        photograin::styleMaps(small.data(), styled.data(), sw, sh, 2, 1e-3f, maps.data());
        const double sx = static_cast<double>(sw) / w, sy = static_cast<double>(sh) / h;
        photograin::applyStyleMaps(maps.data(), sw, sh, big.data(), w, h, 0.5 * sx - 0.5, 0.5 * sy - 0.5, sx, sy, 1.f);
        writeFloats(argv[9], big);
        return 0;
    }
    return 2;
}
