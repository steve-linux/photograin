// SPDX-License-Identifier: GPL-3.0-or-later
// A panorama of RAW shots saved as a linear DNG, so it can be developed like one RAW file.
#pragma once

#include <cstdio>

#include "pano_stitch.h"

namespace photograin {

/**
 * Finishes [blender] (fed with shots developed without a tone curve, in linear Display P3)
 * straight into a 16-bit linear DNG written to [file], row by row. False if cancelled or on a
 * write error.
 */
bool writePanoramaDng(std::FILE* file, PanoBlender& blender, const char* make, const char* model,
                      const PanoProgress& progress);

}  // namespace photograin
