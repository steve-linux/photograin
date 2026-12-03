// SPDX-License-Identifier: GPL-3.0-or-later
// AI noise reduction with ncnn: SCUNet from a model pack. Portable C++: no Android dependency.
#pragma once

#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace ncnn {
class Net;
}

namespace photograin {

class Denoiser {
public:
    /** The model is converted for this square tile (tools/scunet/export.py). */
    static constexpr int kTile = 256;
    /**
     * Neighbouring tiles share 2 * kOverlap pixels, where one fades into the other: the model's
     * result near a tile's edge depends on what lies beyond it, and a hard cut would show.
     */
    static constexpr int kOverlap = 24;

    /** Tile origins covering [n] pixels: from 0, overlapping, the last one ending at n. */
    static std::vector<int> tileOrigins(int n);

    /**
     * Weight of the [i]-th pixel of a tile in the blend: it rises over the part shared with the
     * previous tile and falls over the part shared with the next, unless the tile is [first] or
     * [last] along that axis.
     */
    static float weight(int i, bool first, bool last);

    Denoiser();
    ~Denoiser();

    /**
     * Loads the model from the files [paramPath] and [modelPath] (a model pack); [gpu] asks
     * for Vulkan, used only if a device exists.
     */
    bool loadFiles(const std::string& paramPath, const std::string& modelPath, bool gpu, std::string* error);

    /** Whether inference runs on the GPU. */
    bool gpu() const { return gpu_; }

    /** Number of tiles [run] works through for a [w] x [h] image. */
    static int tileCount(int w, int h);

    /**
     * Removes the noise of a [w] x [h] image of interleaved RGB floats in [rgb] (0..1, values
     * outside are kept: only the change the model makes is added to them) into [out], which may
     * be the same buffer. [progress] is told how many tiles are done of how many; returning false
     * stops the work, and run returns false with an empty [error].
     */
    bool run(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
             std::string* error);

private:
    std::unique_ptr<ncnn::Net> net_;
    bool gpu_ = false;
};

}  // namespace photograin
