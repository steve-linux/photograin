// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <vector>

namespace photograin {

/**
 * The corrections a DNG carries as opcodes (DNG specification 1.4, chapter 7, "Opcode List
 * Processing"), the ones phones write: GainMap (lens shading, per Bayer phase, before
 * demosaicing), FixVignetteRadial and WarpRectilinear (distortion and lateral chromatic
 * aberration, after demosaicing). LibRaw reads these lists but only applies them through the
 * Adobe DNG SDK, which Photograin does not use; this is an implementation from the public
 * specification. Plain C++, no LibRaw or Android dependency.
 */
struct DngGainMap {
    uint32_t top = 0, left = 0, bottom = 0, right = 0;
    uint32_t plane = 0, planes = 1, rowPitch = 1, colPitch = 1;
    uint32_t pointsV = 0, pointsH = 0;
    double spacingV = 0, spacingH = 0, originV = 0, originH = 0;
    uint32_t mapPlanes = 1;
    /** pointsV x pointsH x mapPlanes gains, plane fastest. */
    std::vector<float> gains;

    /** Bilinear gain at relative image position (v, h), each 0..1, for map plane [p]. */
    float at(double v, double h, uint32_t p) const;
};

/** FixVignetteRadial: gain 1 + k0 r^2 + k1 r^4 + ... + k4 r^10, r = 1 at the farthest corner. */
struct DngVignette {
    double k[5] = {0, 0, 0, 0, 0};
    double cx = 0.5, cy = 0.5;
};

/** WarpRectilinear: maps each output pixel to where it reads the uncorrected image. */
struct DngWarp {
    struct Plane {
        double kr[4] = {1, 0, 0, 0};
        double kt[2] = {0, 0};
    };
    /** One entry for all planes, or one per color plane. */
    std::vector<Plane> planes;
    double cx = 0.5, cy = 0.5;
};

struct DngOpcodes {
    /** Gain maps to apply to the CFA data, from OpcodeList2 (and OpcodeList3, see apply). */
    std::vector<DngGainMap> gainMaps;
    /** Gain maps from OpcodeList3: their plane is an RGB channel, not a CFA plane. */
    std::vector<DngGainMap> rgbGainMaps;
    std::vector<DngVignette> vignettes;
    std::vector<DngWarp> warps;

    bool empty() const { return gainMaps.empty() && rgbGainMaps.empty() && vignettes.empty() && warps.empty(); }
    /** True when the file corrects its own lens distortion, so a lens profile would correct it twice. */
    bool correctsDistortion() const { return !warps.empty(); }

    /**
     * Reads one opcode list (big-endian, as the specification fixes); [list] is 1, 2 or 3.
     * Unknown opcodes are skipped. Returns false when the data is malformed.
     */
    bool parse(const uint8_t* data, size_t size, int list);
};

/** A Bayer image before demosaicing, as LibRaw keeps it after unpack(). */
struct CfaImage {
    uint16_t* data = nullptr;
    /** Distance between rows, in samples. */
    size_t pitch = 0;
    /** The image area (DNG ActiveArea) inside the stored data, which opcodes address. */
    int top = 0, left = 0, width = 0, height = 0;
    /** Black level at image-area position (row, col). */
    std::function<float(int row, int col)> black;
    /** CFA color at image-area position: 0 red, 1 or 3 green, 2 blue. */
    std::function<int(int row, int col)> color;
};

/**
 * Applies the gain maps and radial vignetting to the CFA data, above black. Gains are linear,
 * so the OpcodeList3 ones (meant for after demosaicing) can be applied here too, with their RGB
 * plane matched to each photosite's color; doing so keeps the sensor clipping honest.
 */
void applyCfaCorrections(const DngOpcodes& opcodes, const CfaImage& image);

/**
 * Applies the WarpRectilinear corrections to an interleaved 16-bit image with [colors] channels
 * (1 or 3), resampling bilinearly. Pixels that read outside the image repeat its edge.
 */
void applyWarps(const DngOpcodes& opcodes, uint16_t* pixels, int width, int height, int colors);

}  // namespace photograin
