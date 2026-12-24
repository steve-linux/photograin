// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace photograin {

/**
 * An image to save as DNG, written from the public DNG specification 1.4: uncompressed, the
 * raw data in IFD 0. Either Bayer data (one sample per pixel) or linear RGB ("LinearRaw", three
 * samples per pixel, as merged HDR and panoramas are), in 16-bit integers or 32-bit floats.
 * Plain C++, no LibRaw or Android dependency.
 */
struct DngImage {
    int width = 0;
    int height = 0;
    /** 1 for a Bayer mosaic, 3 for linear RGB. */
    int samples = 1;
    /** Exactly one of these holds width x height x samples values. Floats are scene-linear, 1 = white. */
    std::vector<uint16_t> data16;
    std::vector<float> dataFloat;
    /** data16 holds IEEE half floats instead of integers (DNG 1.4 floating point, 16 bits). */
    bool halfFloat = false;
    /** 2x2 Bayer pattern, row by row: 0 red, 1 green, 2 blue. */
    uint8_t cfa[4] = {0, 1, 1, 2};
    float black = 0;
    float white = 65535;
    /** XYZ (D65) to camera RGB, row-major: the DNG ColorMatrix1, with illuminant D65. */
    double colorMatrix[9] = {3.2404542, -1.5371385, -0.4985314, -0.9692660, 1.8760108,
                             0.0415560, 0.0556434, -0.2040259, 1.0572252};  // linear sRGB
    /** Camera RGB of a neutral under the shot's light; 1, 1, 1 when the data is already balanced. */
    double asShotNeutral[3] = {1, 1, 1};
    /** Stops to brighten by default, for floats that keep highlights well above 1. */
    double baselineExposure = 0;
    /** EXIF orientation, 1 to 8. */
    int orientation = 1;
    std::string make = "Photograin";
    std::string model = "Photograin";
    std::string software = "Photograin";
    /** Raw opcode lists to embed, big-endian as the specification fixes; empty for none. */
    std::vector<uint8_t> opcodeList2;
    std::vector<uint8_t> opcodeList3;
};

/** XYZ (D65) to linear Display P3, the primaries Photograin develops RAW files into. */
constexpr double kXyzToDisplayP3[9] = {2.4934969, -0.9313836, -0.4027108, -0.8294890, 1.7626641,
                                       0.0236247, 0.0358458,  -0.0761724, 0.9568845};

/** How the samples are stored. */
enum class DngSample { UINT16, HALF, FLOAT };

/**
 * Writes a DNG whose pixels come row by row from [row], for images too large to hold twice:
 * [image] gives the size, layout and metadata (its data vectors stay empty); [row] fills one
 * row of width x samples values, 2 or 4 bytes each, little-endian. False on a write error.
 */
bool writeDngRows(std::FILE* file, const DngImage& image, DngSample sample,
                  const std::function<void(int y, uint8_t* bytes)>& row);

/** Encodes [image] as a DNG file; empty on bad input. */
std::vector<uint8_t> encodeDng(const DngImage& image);

/** Writes [image] to [path]; false when the input is bad or the file cannot be written. */
bool writeDng(const char* path, const DngImage& image);

}  // namespace photograin
