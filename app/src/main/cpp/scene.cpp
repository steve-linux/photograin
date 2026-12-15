// SPDX-License-Identifier: GPL-3.0-or-later
#include "scene.h"

#include <cmath>
#include <cstring>

#include "net.h"
#include "ncnn_cpu.h"
#include "run_memory.h"
#include "safe_interp.h"

namespace photograin {

SceneModel::SceneModel(int size, const float mean[3], const float deviation[3], int outputs)
    : size_(size), outputs_(outputs) {
    for (int c = 0; c < 3; c++) {
        mean_[c] = mean[c];
        deviation_[c] = deviation[c];
    }
}

SceneModel::~SceneModel() {
    net_.reset();
}

bool SceneModel::loadFiles(const std::string& paramPath, const std::string& modelPath, std::string* error) {
    net_ = std::make_unique<ncnn::Net>();
    // On the CPU in fp32, as checked against the original models (docs/AI_MASKS.md): fp16
    // arithmetic moves the face landmarks by pixels.
    net_->opt.use_vulkan_compute = false;
    net_->opt.use_fp16_packed = false;
    net_->opt.use_fp16_storage = false;
    net_->opt.use_fp16_arithmetic = false;
    net_->opt.use_bf16_storage = false;
    useSafeCpuKernels(*net_);
    SafeInterp::install(*net_);
    if (net_->load_param(paramPath.c_str()) != 0) {
        *error = "Cannot read the model description";
        return false;
    }
    if (net_->load_model(modelPath.c_str()) != 0) {
        *error = "Cannot read the model weights";
        return false;
    }
    return true;
}

bool SceneModel::run(const uint8_t* rgba, int w, int h, int stride, std::vector<std::vector<float>>* out,
                     std::string* error) {
    if (!net_) {
        *error = "Model not loaded";
        return false;
    }
    ncnn::Mat in = ncnn::Mat::from_pixels_resize(rgba, ncnn::Mat::PIXEL_RGBA2RGB, w, h, stride, size_, size_);
    for (int c = 0; c < 3; c++) {
        float* p = in.channel(c);
        const float a = 1 / (255.f * deviation_[c]);
        const float b = -mean_[c] / deviation_[c];
        for (int i = 0; i < size_ * size_; i++) p[i] = p[i] * a + b;
    }
    RunMemory memory(*net_);
    ncnn::Extractor ex = net_->create_extractor();
    memory.attach(ex);
    ex.input("in0", in);
    out->assign(outputs_, {});
    for (int k = 0; k < outputs_; k++) {
        ncnn::Mat result;
        const std::string name = "out" + std::to_string(k);
        if (ex.extract(name.c_str(), result) != 0 || result.empty()) {
            *error = "Inference failed";
            return false;
        }
        // Channels are padded to an alignment in memory: copy them one after the other.
        const size_t plane = static_cast<size_t>(result.w) * result.h * result.d;
        std::vector<float>& values = (*out)[k];
        values.resize(plane * result.c);
        for (int c = 0; c < result.c; c++) {
            std::memcpy(values.data() + plane * c, result.channel(c), plane * sizeof(float));
        }
        for (float v : values) {
            if (!std::isfinite(v)) {
                *error = "Invalid model output";
                return false;
            }
        }
    }
    return true;
}

}  // namespace photograin
