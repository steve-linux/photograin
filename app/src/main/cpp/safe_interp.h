// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <algorithm>
#include <cstring>
#include <vector>

#include "layer.h"
#include "net.h"
#include "paramdict.h"

namespace photograin {

/**
 * ncnn's Interp, except that a bilinear resize of a blob one pixel wide or high no longer reads
 * memory outside it. ncnn takes such a pixel and the one before it, weighting that one by 0,
 * and 0 times whatever happens to be there is NaN when that memory holds a NaN or an infinity:
 * the DeepLab scene model upsamples its 1x1 image pooling this way, so in the app, where that
 * memory has been used before, it failed on most photos with "Invalid model output". The blob is
 * repeated to two pixels on that side first, which gives the same result without the stray read.
 */
class SafeInterp : public ncnn::Layer {
public:
    SafeInterp() : inner_(ncnn::create_layer_cpu("Interp")) { copyFlags(); }
    ~SafeInterp() override { delete inner_; }

    /** Makes [net] use this in place of ncnn's Interp; call before loading the model. */
    static void install(ncnn::Net& net) {
        net.register_custom_layer("Interp", [](void*) -> ncnn::Layer* { return new SafeInterp(); });
    }

    int load_param(const ncnn::ParamDict& pd) override {
        resizeType_ = pd.get(0, 0);
        outH_ = pd.get(3, 0);
        outW_ = pd.get(4, 0);
        const int ret = inner_->load_param(pd);
        copyFlags();
        return ret;
    }

    int load_model(const ncnn::ModelBin& mb) override { return inner_->load_model(mb); }

    int create_pipeline(const ncnn::Option& opt) override {
        inner_->featmask = featmask;
        return inner_->create_pipeline(opt);
    }

    int destroy_pipeline(const ncnn::Option& opt) override { return inner_->destroy_pipeline(opt); }

    int forward(const std::vector<ncnn::Mat>& bottoms, std::vector<ncnn::Mat>& tops, const ncnn::Option& opt) const override {
        return inner_->forward(bottoms, tops, opt);
    }

    int forward(const ncnn::Mat& bottom, ncnn::Mat& top, const ncnn::Option& opt) const override {
        // Only with a fixed output size: with a scale, a wider input would give a wider output.
        if (resizeType_ == 2 && outW_ > 0 && outH_ > 0 && bottom.dims == 3 && (bottom.w == 1 || bottom.h == 1)) {
            ncnn::Mat wider = repeated(bottom, std::max(bottom.w, 2), std::max(bottom.h, 2), opt);
            if (wider.empty()) return -100;
            return inner_->forward(wider, top, opt);
        }
        return inner_->forward(bottom, top, opt);
    }

    /** [src] with its last column and row repeated up to [w] by [h]. */
    static ncnn::Mat repeated(const ncnn::Mat& src, int w, int h, const ncnn::Option& opt) {
        ncnn::Mat dst;
        dst.create(w, h, src.c, src.elemsize, src.elempack, opt.workspace_allocator);
        if (dst.empty()) return dst;
        const size_t e = src.elemsize;
        for (int q = 0; q < src.c; q++) {
            const ncnn::Mat from = src.channel(q);
            ncnn::Mat to = dst.channel(q);
            for (int y = 0; y < h; y++) {
                const unsigned char* row = from.row<const unsigned char>(std::min(y, src.h - 1));
                unsigned char* out = to.row<unsigned char>(y);
                for (int x = 0; x < w; x++) std::memcpy(out + x * e, row + std::min(x, src.w - 1) * e, e);
            }
        }
        return dst;
    }

private:
    void copyFlags() {
        one_blob_only = inner_->one_blob_only;
        support_inplace = inner_->support_inplace;
        support_packing = inner_->support_packing;
        support_bf16_storage = inner_->support_bf16_storage;
        support_fp16_storage = inner_->support_fp16_storage;
        support_int8_storage = inner_->support_int8_storage;
        support_any_packing = inner_->support_any_packing;
        support_vulkan = false;
    }

    ncnn::Layer* inner_;
    int resizeType_ = 0;
    int outW_ = 0;
    int outH_ = 0;
};

}  // namespace photograin
