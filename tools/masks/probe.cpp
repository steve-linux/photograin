// SPDX-License-Identifier: GPL-3.0-or-later
// Runs one model of the masks pack with the app's SceneModel, on the host.
// Usage: masks_probe model.param model.bin size mean deviation outputs input.rgba output.f32
// input.rgba holds size * size RGBA pixels; every output is written to output.f32, one after
// the other, as little-endian floats. mean and deviation apply to all three channels.
#include <fstream>
#include <iostream>
#include <iterator>
#include <string>
#include <vector>

#include "scene.h"

int main(int argc, char** argv) {
    if (argc != 9) {
        std::cerr << "usage: masks_probe model.param model.bin size mean deviation outputs input.rgba output.f32\n";
        return 2;
    }
    const int size = std::stoi(argv[3]);
    const float m = std::stof(argv[4]), d = std::stof(argv[5]);
    const float mean[3] = {m, m, m}, deviation[3] = {d, d, d};
    std::ifstream input(argv[7], std::ios::binary);
    std::vector<uint8_t> rgba((std::istreambuf_iterator<char>(input)), {});
    if (rgba.size() != static_cast<size_t>(size) * size * 4) return 3;
    photograin::SceneModel model(size, mean, deviation, std::stoi(argv[6]));
    std::string error;
    std::vector<std::vector<float>> out;
    if (!model.loadFiles(argv[1], argv[2], &error) || !model.run(rgba.data(), size, size, size * 4, &out, &error)) {
        std::cerr << error << "\n";
        return 4;
    }
    std::ofstream output(argv[8], std::ios::binary);
    for (const auto& values : out) {
        output.write(reinterpret_cast<const char*>(values.data()), static_cast<std::streamsize>(values.size() * sizeof(float)));
        std::cerr << "output " << values.size() << " values\n";
    }
    return output ? 0 : 5;
}
