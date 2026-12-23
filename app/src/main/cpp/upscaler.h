// SPDX-License-Identifier: GPL-3.0-or-later
// Real-ESRGAN 4x super-resolution with ncnn. Portable C++: no Android dependency.
#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace ncnn {
class Net;
}

namespace photograin {

/**
 * [first] * [t] + [second] * (1 - [t]) for two ncnn weight files of the network described by
 * [param]: same layers, fp16 convolution weights, fp32 biases and PReLU slopes. False if the files
 * do not match [param].
 */
bool blendWeights(const std::string& param, const std::vector<unsigned char>& first,
                  const std::vector<unsigned char>& second, float t, std::vector<unsigned char>* out);

class Upscaler {
public:
    static constexpr int kScale = 4;

    Upscaler();
    ~Upscaler();

    /**
     * Loads an ncnn model from memory; [gpu] asks for Vulkan, used only if a device exists.
     * With [weak], the weights of the same network trained to remove less noise
     * (realesr-general-wdn-x4v3), the two are mixed as Real-ESRGAN does: [denoise] 1 is [model]
     * alone, 0 is [weak] alone.
     */
    bool load(const std::string& param, std::vector<unsigned char> model, const std::vector<unsigned char>& weak,
              float denoise, bool gpu, std::string* error);

    /** Whether inference runs on the GPU. */
    bool gpu() const { return gpu_; }

    /**
     * Enlarges a premultiplied RGBA image [kScale] times into [out] (RGBA, kScale*w x kScale*h).
     * Works in overlapping tiles so memory stays bounded whatever the image size. The model sees
     * only RGB: with [alpha], the transparency is enlarged by interpolation and put back. Stops
     * with an error between tiles once [cancel] is set.
     */
    bool run(const uint8_t* rgba, int w, int h, int stride, uint8_t* out, int outStride, bool alpha,
             const std::atomic<bool>* cancel, std::string* error);

private:
    std::unique_ptr<ncnn::Net> net_;
    std::vector<unsigned char> model_;  // ncnn reads weights in place, so they must outlive net_
    bool gpu_ = false;
};

}  // namespace photograin
