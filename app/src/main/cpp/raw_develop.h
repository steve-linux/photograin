// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "libraw/libraw.h"

namespace photograin {

/** How Bayer data is turned into full-color pixels. */
enum class Demosaic : int {
    /** LibRaw's AHD, what Photograin used before. */
    AHD = 0,
    /** Ratio Corrected Demosaicing (Luis Sanz Rodríguez), RawTherapee's default: sharp, few artifacts, fast. */
    RCD = 1,
    /** Aliasing Minimization and Zipper Elimination (Emil Martinec): the finest detail at low ISO, slower. */
    AMAZE = 2,
};

struct DevelopOptions {
    Demosaic demosaic = Demosaic::RCD;
    /**
     * Rebuilds clipped channels from the colors around them (RawTherapee's color propagation)
     * instead of blending them toward white.
     */
    bool reconstructHighlights = true;
    /**
     * Linear output (no sRGB curve) with every channel clipped at the sensor's white, for a true
     * HDR merge: clipped values must read as clipped there, and nothing is rebuilt.
     */
    bool linear = false;
};

/**
 * LibRaw with Photograin's own steps hooked into dcraw_process(): demosaicing by RCD or AMaZE
 * and highlight reconstruction, both from librtprocess (GPL-3.0-or-later, the algorithms of
 * RawTherapee). The rest (white balance, color matrix, output curve) stays LibRaw's.
 */
class RawProcessor : public LibRaw {
public:
    RawProcessor();

    /** Sets the options for the next dcraw_process(); call after unpack(). */
    void prepare(const DevelopOptions& options, bool halfSize);

private:
    static void interpolateBayer(void* self);
    static void afterInterpolate(void* self);

    void demosaicStrips();
    void reconstructHighlights();

    DevelopOptions options_;
};

}  // namespace photograin
