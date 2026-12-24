// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>

namespace photograin {

/**
 * A lens profile as LensMapping lays it out (see model/LensCorrection.kt): the same radial
 * model the GPU applies when editing, for shots corrected on the CPU before stitching.
 */
struct LensUndistort {
    double axisX = 1, axisY = 1, scale = 1;
    /** Radial distortion factor, constant term first, on the radius of the lens's own image. */
    double distortion[5] = {1, 0, 0, 0, 0};
    /** 0 rectilinear, else a fisheye projection numbered as LensProjection. */
    int projection = 0;
    double focal = 0;
    /** Lateral chromatic aberration of red and blue, on the distorted radius. */
    double red[3] = {1, 0, 0};
    double blue[3] = {1, 0, 0};
    /** PA vignetting model, in linear light, at the distorted radius times vignetteScale. */
    double vignette[3] = {0, 0, 0};
    double vignetteScale = 1;
    /** The pixels are linear light already (a RAW developed without a curve), not sRGB-encoded. */
    bool linear = false;
};

/**
 * Corrects an RGBA image in place: 8 bits per channel or half floats, sRGB-encoded unless
 * [LensUndistort.linear] (the vignetting is undone in linear light), rows [stride] bytes apart.
 * False if out of memory.
 */
bool undistort(const LensUndistort& lens, void* pixels, int width, int height, int stride, bool half);

}  // namespace photograin
