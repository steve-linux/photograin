// SPDX-License-Identifier: GPL-3.0-or-later
// A true HDR merge of bracketed RAW frames: scene-linear radiance, saved as a floating point DNG
// that keeps every stop the brackets caught (exposure fusion, in hdr_merge.h, makes a finished
// 8-bit picture instead). Plain C++ with no Android dependency.
#pragma once

#include <cstdio>
#include <vector>

#include "hdr_merge.h"

namespace photograin {

/** Linear sources: RGBA half floats, 0..1, as LibRaw develops RAW files with a linear curve. */
struct RadianceMerge {
    /** Brightness of each frame relative to the reference (2 = one stop brighter). */
    std::vector<float> ratio;
    /** The largest merged value, in units of the reference's white. */
    float peak = 1;
};

/**
 * Works out how much brighter each aligned frame is than the reference, from the pixels both
 * expose well (the files' own exposure data is often rounded), and the merged peak.
 * [sources] must be half floats. Returns false if cancelled.
 */
bool planRadiance(const std::vector<HdrSource>& sources, const HdrResult& alignment, bool deghost,
                  RadianceMerge* plan, const HdrProgress& progress);

/**
 * Merges row [y] of the aligned area into [rgb] (width x 3 floats, reference white = 1): every
 * frame where it is not clipped, weighted by how much light it caught, so the brightest
 * frames clean the shadows and the darkest keep the highlights. With [deghost], frames that
 * disagree with the reference where it is well exposed are left out there.
 */
void radianceRow(const std::vector<HdrSource>& sources, const HdrResult& alignment, const RadianceMerge& plan,
                 bool deghost, int y, float* rgb);

/**
 * Merges and writes the whole DNG to [file] (Display P3 linear primaries, D65), scaled so the
 * peak is the DNG's white, with a baseline exposure that shows the reference's brightness.
 */
bool writeRadianceDng(std::FILE* file, const std::vector<HdrSource>& sources, const HdrResult& alignment,
                      bool deghost, const char* make, const char* model, int orientation,
                      const HdrProgress& progress);

}  // namespace photograin
