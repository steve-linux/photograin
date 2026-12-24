// SPDX-License-Identifier: GPL-3.0-or-later
#include "pano_dng.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

#include "dng_writer.h"

namespace photograin {

bool writePanoramaDng(std::FILE* file, PanoBlender& blender, const char* make, const char* model,
                      const PanoProgress& progress) {
    if (file == nullptr || blender.width() <= 0 || blender.height() <= 0) return false;
    DngImage meta;
    meta.width = blender.width();
    meta.height = blender.height();
    meta.samples = 3;
    meta.white = 65535;
    std::copy(kXyzToDisplayP3, kXyzToDisplayP3 + 9, meta.colorMatrix);
    if (make != nullptr && *make) meta.make = make;
    if (model != nullptr && *model) meta.model = model;
    meta.software = "Photograin Panorama";
    auto scaled = [&](float f) { return progress ? progress(f) : true; };
    if (!blender.collapse([&](float f) { return scaled(0.8f * f); })) return false;
    std::vector<float> rgb(static_cast<size_t>(meta.width) * 3);
    bool cancelled = false;
    const bool ok = writeDngRows(file, meta, DngSample::UINT16, [&](int y, uint8_t* bytes) {
        if (cancelled) return;
        blender.row(y, rgb.data());
        auto* out = reinterpret_cast<uint16_t*>(bytes);
        for (size_t i = 0; i < rgb.size(); ++i) {
            out[i] = static_cast<uint16_t>(std::lround(std::clamp(rgb[i], 0.f, 1.f) * 65535));
        }
        if ((y & 63) == 0 && !scaled(0.8f + 0.2f * y / meta.height)) cancelled = true;
    });
    return ok && !cancelled;
}

}  // namespace photograin
