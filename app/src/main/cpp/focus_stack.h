// SPDX-License-Identifier: GPL-3.0-or-later
// Focus stacking: photos of one scene focused at different distances, merged so that every
// part is taken from the photo where it is sharpest. Frames are lined up with a similarity
// transform (focus breathing changes the magnification slightly; handheld shots also shift
// and turn), found by coarse-to-fine Gauss-Newton on gray images. The merge picks, per
// Laplacian pyramid coefficient, the frame with the most local contrast, after P. J. Burt and
// R. J. Kolczynski, "Enhanced image capture through fusion" (ICCV 1993); the coarsest level is
// averaged. Plain C++ with no Android dependency.
#pragma once

#include <cstdint>
#include <memory>
#include <vector>

#include "hdr_merge.h"

namespace photograin {

/**
 * Where a pixel of one image is found in another, around the image center c:
 * q - c = [a -b; b a] (p - c) + (tx, ty). a = scale * cos(angle), b = scale * sin(angle).
 */
struct Similarity {
    float a = 1, b = 0, tx = 0, ty = 0;
};

/**
 * The similarity that maps pixels of [fixed] to where the same content is in [moving]; both
 * are [w] x [h] gray planes. Returns false if the images have too little detail to line up.
 */
bool estimateSimilarity(const std::vector<uint8_t>& fixed, const std::vector<uint8_t>& moving, int w, int h,
                        Similarity* out);

/** An 8-bit gray plane of [s], for [estimateSimilarity]. */
std::vector<uint8_t> grayOf(const HdrSource& s);

/**
 * Merges frames one at a time, so only one has to be in memory: [add] each, then [finish].
 * Works on an output of [width] x [height] pixels.
 */
class FocusFuser {
public:
    FocusFuser(int width, int height);
    ~FocusFuser();

    /**
     * Adds [frame]: output pixel (i, j) is the frame's content at [toFrame] of (cropX + i,
     * cropY + j), with the transform's center at the frame's center.
     */
    void add(const HdrSource& frame, const Similarity& toFrame, int cropX, int cropY);

    /** Writes the merge to [out], RGBA at 8 bits, rows [stride] bytes apart. */
    void finish(uint8_t* out, int stride);

    int frames() const;

private:
    struct State;
    std::unique_ptr<State> state_;
};

}  // namespace photograin
