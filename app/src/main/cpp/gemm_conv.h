// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "layer.h"

namespace photograin {

/**
 * ncnn's Gemm with constant weights, worked out on the GPU as a 1x1 Convolution. SCUNet's
 * linear layers come from pnnx as Gemm on a [rows x features] matrix, and ncnn's Gemm shader
 * without subgroup operations (off: they compute wrong values on the Adreno 642L) is slow: on a
 * Galaxy A52s its 112 Gemm took 48% of a tile, 42 ms each, while the 117 convolutions together
 * took 6%. Here the matrix is transposed so the features become channels, goes through ncnn's
 * Convolution, which reads the same weights, and is transposed back: the same sums, with the
 * same precision, in a few milliseconds.
 *
 * Register it in place of the built-in layer with Net::register_custom_layer("Gemm", ...) before
 * load_param, for nets that run on the GPU only. A Gemm of another kind, or an input that is not
 * a matrix, goes to ncnn's own Gemm, loaded with the same weights.
 */
class GemmAsConvolution : public ncnn::Layer {
public:
    GemmAsConvolution();
    ~GemmAsConvolution() override;

    static ncnn::Layer* create(void* userdata);
    static void destroy(ncnn::Layer* layer, void* userdata);

    int load_param(const ncnn::ParamDict& pd) override;
    int load_model(const ncnn::ModelBin& mb) override;
    int create_pipeline(const ncnn::Option& opt) override;
    int destroy_pipeline(const ncnn::Option& opt) override;

    using ncnn::Layer::forward;
    int forward(const ncnn::Mat& bottom, ncnn::Mat& top, const ncnn::Option& opt) const override;
#if NCNN_VULKAN
    int upload_model(ncnn::VkTransfer& cmd, const ncnn::Option& opt) override;
    int forward(const ncnn::VkMat& bottom, ncnn::VkMat& top, ncnn::VkCompute& cmd, const ncnn::Option& opt) const override;
#endif

    /** Whether the Gemm's parameters are the kind worked out as a convolution. */
    bool convertible() const { return convertible_; }

private:
    ncnn::Layer* make(const char* type, const ncnn::ParamDict& pd) const;

    bool convertible_ = false;
    int n_ = 0;  // outputs: the weights' rows
    int k_ = 0;  // inputs: the weights' columns
    bool bias_ = false;
    ncnn::Mat weights_;  // n x k, as Gemm loads them with transB
    ncnn::Mat bias_data_;
    ncnn::Layer* gemm_ = nullptr;      // ncnn's Gemm, for what the convolution does not cover
    ncnn::Layer* conv_ = nullptr;      // 1x1 Convolution, k to n channels
    ncnn::Layer* transpose_ = nullptr; // Permute of a matrix
};

}  // namespace photograin
