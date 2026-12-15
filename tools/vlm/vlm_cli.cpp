// SPDX-License-Identifier: GPL-3.0-or-later
// Tries the photo assistant's model on a computer:
//   vlm_cli model.gguf mmproj.gguf photo.ppm "question" ["another question" ...]
// The photo is a binary PPM (P6), e.g. from: convert photo.jpg -resize 448x448 photo.ppm
#include <cstdio>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#include "vlm.h"

static bool readPpm(const char *path, std::vector<uint8_t> *rgb, int *w, int *h) {
    std::ifstream in(path, std::ios::binary);
    std::string magic;
    int max = 0;
    in >> magic >> *w >> *h >> max;
    in.get();
    if (magic != "P6" || max != 255 || *w <= 0 || *h <= 0) return false;
    rgb->resize(static_cast<size_t>(*w) * *h * 3);
    in.read(reinterpret_cast<char *>(rgb->data()), static_cast<std::streamsize>(rgb->size()));
    return static_cast<bool>(in);
}

int main(int argc, char **argv) {
    if (argc < 5) {
        fprintf(stderr, "usage: %s model.gguf mmproj.gguf photo.ppm question...\n", argv[0]);
        return 2;
    }
    std::vector<uint8_t> rgb;
    int w = 0, h = 0;
    if (!readPpm(argv[3], &rgb, &w, &h)) {
        fprintf(stderr, "cannot read %s\n", argv[3]);
        return 1;
    }
    std::string error;
    auto vlm = pg::Vlm::load(argv[1], argv[2], 4, &error);
    if (!vlm) {
        fprintf(stderr, "%s\n", error.c_str());
        return 1;
    }
    vlm->start("You are a photo editing assistant. Answer briefly, in the user's language.", rgb.data(), w, h);
    for (int i = 4; i < argc; ++i) {
        printf("> %s\n", argv[i]);
        std::string answer;
        bool ok = vlm->ask(argv[i], 256, [](const std::string &piece) {
            fputs(piece.c_str(), stdout);
            fflush(stdout);
            return true;
        }, &answer);
        printf("\n");
        if (!ok) {
            fprintf(stderr, "error: %s\n", answer.c_str());
            return 1;
        }
    }
    return 0;
}
