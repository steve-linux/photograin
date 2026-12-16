// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <memory>

#include "allocator.h"
#include "net.h"
#if NCNN_VULKAN
#include "gpu.h"
#endif

namespace photograin {

/**
 * The memory a net works in during one run, given back when the run ends. Left to itself, a net
 * pools the blobs of its runs for as long as it stays loaded: the largest run of SCUNet, IS-Net
 * or MobileSAM keeps hundreds of megabytes, and with a few of them loaded Android closed the app.
 * Declare it before the Extractor and the Mats of the run, so they are gone when it goes; a Mat
 * kept after the run must be a clone.
 */
class RunMemory {
public:
    explicit RunMemory(const ncnn::Net& net) {
        blob_.set_size_compare_ratio(0.f);
        workspace_.set_size_compare_ratio(0.f);
#if NCNN_VULKAN
        if (net.opt.use_vulkan_compute && net.vulkan_device() != nullptr) {
            vkBlob_ = std::make_unique<ncnn::VkBlobAllocator>(net.vulkan_device());
            vkStaging_ = std::make_unique<ncnn::VkStagingAllocator>(net.vulkan_device());
        }
#else
        (void)net;
#endif
    }

    RunMemory(const RunMemory&) = delete;
    RunMemory& operator=(const RunMemory&) = delete;

    /** Makes [ex] take its memory from here instead of the net's own pools. */
    void attach(ncnn::Extractor& ex) {
        ex.set_blob_allocator(&blob_);
        ex.set_workspace_allocator(&workspace_);
#if NCNN_VULKAN
        if (vkBlob_) {
            ex.set_blob_vkallocator(vkBlob_.get());
            ex.set_workspace_vkallocator(vkBlob_.get());
            ex.set_staging_vkallocator(vkStaging_.get());
        }
#endif
    }

private:
    ncnn::PoolAllocator blob_;
    ncnn::PoolAllocator workspace_;
#if NCNN_VULKAN
    std::unique_ptr<ncnn::VkBlobAllocator> vkBlob_;
    std::unique_ptr<ncnn::VkStagingAllocator> vkStaging_;
#endif
};

}  // namespace photograin
