// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <vector>

#include "libraw/libraw.h"
#include "raw_develop.h"

namespace photograin {

struct DngOpcodes;

/** Size of the developed image as stored, before orientation, plus the LibRaw flip code. */
struct RawInfo {
    int width = 0;
    int height = 0;
    /** LibRaw orientation: 0 none, 3 = 180 degrees, 5 = 90 counter-clockwise, 6 = 90 clockwise. */
    int flip = 0;
    const char* make = "";
    const char* model = "";
    const char* lens = "";
    float focal = 0;
    float aperture = 0;
    /** The file corrects its own lens distortion (a DNG with WarpRectilinear), so no profile applies. */
    bool correctsLens = false;
};

/**
 * What white balance needs to know about the camera, read with the metadata. Multipliers are
 * R, G, B with green at 1; a preset row of zeros means the file does not record that preset.
 */
struct RawColorInfo {
    /** 3 for RGB sensors; white balance presets are offered only then. */
    int colors = 0;
    /** The multipliers develop() uses: the camera's as-shot ones, or daylight when it has none. */
    float asShot[3] = {0, 0, 0};
    /** Multipliers that make D65 daylight neutral, from the camera's color matrix. */
    float daylight[3] = {0, 0, 0};
    /** Linear sRGB from white-balanced camera RGB, row-major. */
    float rgbCam[9] = {0, 0, 0, 0, 0, 0, 0, 0, 0};
    /** Camera presets: daylight, cloudy, shade, tungsten, fluorescent, flash. */
    float presets[6][3] = {};
};

/**
 * One camera RAW file. Pixels are developed to 16-bit Display P3 with the camera white balance and are
 * left unrotated: callers apply [RawInfo::flip] themselves, like an EXIF orientation. A DNG's own
 * lens corrections (its opcode lists, see dng_opcodes.h) are applied, as phones expect.
 * Each call opens the file afresh, so probe(), develop() and thumbnail() are independent.
 */
class RawDecoder {
public:
    RawDecoder();
    ~RawDecoder();
    RawDecoder(const RawDecoder&) = delete;
    RawDecoder& operator=(const RawDecoder&) = delete;

    /** Every method returns 0 on success or a LibRaw error code; see errorMessage(). */
    int openFile(const char* path);
    int openBuffer(const void* data, size_t size);

    /** Reads the output size without decoding pixels. Call right after open. */
    int probe(RawInfo* info);

    /** Reads the white balance data; call after probe(). */
    void colorInfo(RawColorInfo* info) const;

    /**
     * Decodes and demosaics. halfSize skips demosaicing and halves each side, for previews.
     * Without autoBright every file keeps its exposure, as an HDR merge of brackets needs.
     */
    int develop(bool halfSize, bool autoBright = true, const DevelopOptions& options = DevelopOptions());
    int developedWidth() const;
    int developedHeight() const;
    /**
     * Writes the developed image as RGBA half floats (IEEE 754 binary16, 0..1), rows [stride]
     * bytes apart. 16 bits per channel keep smooth gradients when shadows are pushed hard.
     */
    void copyRgbaHalf(uint16_t* dst, size_t stride) const;

    /** Extracts the embedded JPEG preview, if the file has one. */
    int thumbnail(std::vector<uint8_t>* jpeg);

    static const char* errorMessage(int code);

private:
    void releaseImage();
    /** Applies a DNG's gain maps and radial vignetting to the CFA data, before demosaicing. */
    void applyLensShading(const DngOpcodes& opcodes);

    std::unique_ptr<RawProcessor> raw_;
    libraw_processed_image_t* image_ = nullptr;
};

}  // namespace photograin
