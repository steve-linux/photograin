// SPDX-License-Identifier: GPL-3.0-or-later
// The models of the masks pack (people, face landmarks, scene) with ncnn: each reads a square
// RGB image and gives one or more float tensors, which the app reads in Kotlin. Portable C++:
// no Android dependency.
#pragma once

#include <cstdint>
#include <memory>
#include <string>
#include <vector>

namespace ncnn {
class Net;
}

namespace photograin {

class SceneModel {
public:
    /**
     * A model that sees a [size] square, with each channel c normalized as
     * (v / 255 - mean[c]) / deviation[c], and gives [outputs] tensors named out0, out1...
     */
    SceneModel(int size, const float mean[3], const float deviation[3], int outputs);
    ~SceneModel();

    /** Loads the model from the files of a pack; ncnn reads the weights as it goes. */
    bool loadFiles(const std::string& paramPath, const std::string& modelPath, std::string* error);

    int size() const { return size_; }
    int outputs() const { return outputs_; }

    /**
     * Runs the model on an RGBA image, resized to size() squared if it is not. [out] receives
     * each output's values in ncnn's order (channel, row, column, without padding).
     */
    bool run(const uint8_t* rgba, int w, int h, int stride, std::vector<std::vector<float>>* out, std::string* error);

private:
    int size_;
    int outputs_;
    float mean_[3];
    float deviation_[3];
    std::unique_ptr<ncnn::Net> net_;
};

}  // namespace photograin
