// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "net.h"

namespace photograin {

/**
 * CPU settings every model shares. ncnn's 3x3 Winograd convolution gives wrong results with more
 * than one thread on some phones: on a Galaxy A52s 5G (Snapdragon 778G, Cortex-A78 and A55) the
 * sky model left bands of sky out in 4 runs out of 4 with any core choice or thread count from 2,
 * and never without Winograd (tools/sky/thread_probe.cpp). It does not happen on x86 or under
 * emulation, so it cannot be checked in CI. Without it the sky model takes about 2.2 s instead
 * of 1.5 s there; the GPU's convolutions are not affected.
 */
inline void useSafeCpuKernels(ncnn::Net& net) {
    if (!net.opt.use_vulkan_compute) net.opt.use_winograd_convolution = false;
}

}  // namespace photograin
