// SPDX-License-Identifier: GPL-3.0-or-later
#include "gemm_conv.h"

#include "modelbin.h"
#include "paramdict.h"
#if NCNN_VULKAN
#include "command.h"
#include "gpu.h"
#endif

namespace photograin {

GemmAsConvolution::GemmAsConvolution() {
    one_blob_only = true;
    support_inplace = false;
    support_vulkan = true;
    support_vulkan_packing = true;
}

GemmAsConvolution::~GemmAsConvolution() {
    delete gemm_;
    delete conv_;
    delete transpose_;
}

ncnn::Layer* GemmAsConvolution::create(void* /*userdata*/) {
    return new GemmAsConvolution();
}

void GemmAsConvolution::destroy(ncnn::Layer* layer, void* /*userdata*/) {
    delete layer;
}

ncnn::Layer* GemmAsConvolution::make(const char* type, const ncnn::ParamDict& pd) const {
    ncnn::Layer* layer = nullptr;
#if NCNN_VULKAN
    if (vkdev) layer = ncnn::create_layer_vulkan(type);
#endif
    if (!layer) layer = ncnn::create_layer_cpu(type);
    if (!layer) return nullptr;
#if NCNN_VULKAN
    layer->vkdev = vkdev;
#endif
    if (layer->load_param(pd) != 0) {
        delete layer;
        return nullptr;
    }
    return layer;
}

int GemmAsConvolution::load_param(const ncnn::ParamDict& pd) {
    gemm_ = make("Gemm", pd);
    if (!gemm_) return -1;
    const int constantC = pd.get(6, 0);
    convertible_ = pd.get(0, 1.f) == 1.f && pd.get(1, 1.f) == 1.f  // alpha, beta
                   && pd.get(2, 0) == 0 && pd.get(3, 0) == 1         // A as it is, B transposed
                   && pd.get(4, 0) == 0 && pd.get(5, 0) == 1         // A the input, B constant
                   && (constantC == 0 || pd.get(10, -1) == 4)        // no bias, or one per output
                   && pd.get(11, 0) == 0 && pd.get(12, 0) == 0 && pd.get(13, 0) == 0 && pd.get(14, 0) == 0
                   && pd.get(18, 0) == 0                             // no int8
                   && pd.get(8, 0) > 0 && pd.get(9, 0) > 0;
#if NCNN_VULKAN
    convertible_ = convertible_ && vkdev != nullptr;
#else
    convertible_ = false;
#endif
    if (!convertible_) return 0;
    n_ = pd.get(8, 0);
    k_ = pd.get(9, 0);
    bias_ = constantC == 1;

    ncnn::ParamDict conv;
    conv.set(0, n_);         // num_output
    conv.set(1, 1);          // kernel_w
    conv.set(11, 1);         // kernel_h
    conv.set(5, bias_ ? 1 : 0);
    conv.set(6, n_ * k_);    // weight_data_size
    conv_ = make("Convolution", conv);
    ncnn::ParamDict transpose;
    transpose.set(0, 1);     // order_type 1: w and h swapped
    transpose_ = make("Permute", transpose);
    if (!conv_ || !transpose_) return -1;
    return 0;
}

int GemmAsConvolution::load_model(const ncnn::ModelBin& mb) {
    if (!convertible_) return gemm_->load_model(mb);
    // As Gemm reads them: B transposed (n rows of k), then C, one value per output.
    weights_ = mb.load(k_, n_, 0);
    if (weights_.empty()) return -100;
    if (bias_) {
        bias_data_ = mb.load(n_, 1, 0);
        if (bias_data_.empty()) return -100;
    }
    {
        const ncnn::Mat mats[2] = {weights_, bias_data_};
        if (gemm_->load_model(ncnn::ModelBinFromMatArray(mats)) != 0) return -100;
    }
    const ncnn::Mat mats[2] = {weights_.reshape(n_ * k_), bias_ ? bias_data_.reshape(n_) : ncnn::Mat()};
    return conv_->load_model(ncnn::ModelBinFromMatArray(mats));
}

int GemmAsConvolution::create_pipeline(const ncnn::Option& opt) {
    if (int ret = gemm_->create_pipeline(opt)) return ret;
    if (!convertible_) return 0;
    if (int ret = conv_->create_pipeline(opt)) return ret;
    if (int ret = transpose_->create_pipeline(opt)) return ret;
    if (opt.lightmode) {
        weights_.release();
        bias_data_.release();
    }
    return 0;
}

int GemmAsConvolution::destroy_pipeline(const ncnn::Option& opt) {
    if (gemm_) gemm_->destroy_pipeline(opt);
    if (conv_) conv_->destroy_pipeline(opt);
    if (transpose_) transpose_->destroy_pipeline(opt);
    return 0;
}

int GemmAsConvolution::forward(const ncnn::Mat& bottom, ncnn::Mat& top, const ncnn::Option& opt) const {
    return gemm_->forward(bottom, top, opt);
}

#if NCNN_VULKAN
int GemmAsConvolution::upload_model(ncnn::VkTransfer& cmd, const ncnn::Option& opt) {
    if (int ret = gemm_->upload_model(cmd, opt)) return ret;
    if (!convertible_) return 0;
    if (int ret = conv_->upload_model(cmd, opt)) return ret;
    return transpose_->upload_model(cmd, opt);
}

namespace {
/**
 * [m] (a matrix of [rows] rows of [w] values, packed along the rows) seen as [rows] channels of
 * [w] x 1 pixels or back, without copying: the two lay out their values the same way when a
 * channel's values need no padding. An empty VkMat when they do.
 */
ncnn::VkMat asChannels(const ncnn::VkMat& m) {
    ncnn::VkMat view = m;
    const size_t bytes = static_cast<size_t>(m.w) * m.elemsize;
    if (bytes % 16 != 0) return ncnn::VkMat();
    view.dims = 3;
    view.h = 1;
    view.d = 1;
    view.c = m.h;
    view.cstep = m.w;
    return view;
}

ncnn::VkMat asMatrix(const ncnn::VkMat& m) {
    ncnn::VkMat view = m;
    if (m.h != 1 || m.d != 1 || m.cstep != static_cast<size_t>(m.w)) return ncnn::VkMat();
    view.dims = 2;
    view.h = m.c;
    view.d = 1;
    view.c = 1;
    view.cstep = static_cast<size_t>(m.w) * m.c;
    return view;
}
}  // namespace

int GemmAsConvolution::forward(const ncnn::VkMat& bottom, ncnn::VkMat& top, ncnn::VkCompute& cmd,
                               const ncnn::Option& opt) const {
    if (!convertible_ || bottom.dims != 2 || bottom.w != k_) return gemm_->forward(bottom, top, cmd, opt);
    // rows x k -> k channels of rows pixels -> n channels -> rows x n.
    ncnn::VkMat columns;
    if (int ret = transpose_->forward(bottom, columns, cmd, opt)) return ret;
    const ncnn::VkMat in = asChannels(columns);
    if (in.empty()) return gemm_->forward(bottom, top, cmd, opt);
    ncnn::VkMat out;
    if (int ret = conv_->forward(in, out, cmd, opt)) return ret;
    const ncnn::VkMat matrix = asMatrix(out);
    if (matrix.empty()) return gemm_->forward(bottom, top, cmd, opt);
    return transpose_->forward(matrix, top, cmd, opt);
}
#endif

}  // namespace photograin
