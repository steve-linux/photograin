// SPDX-License-Identifier: GPL-3.0-or-later
// SCUNet on the phone's GPU: tile times and difference from the CPU in fp32 under different
// precisions and with the app's GemmAsConvolution, on a synthetic noisy picture.
// Usage: gpu_probe param bin before.param [prof]: the app's description, the pack's weights and the
// description before simplify_param.py. With "prof", built with NCNN_BENCHMARK, it prints the
// time of every layer of a warm run instead (stderr, after a line "=== profile <variant>").
#include "gemm_conv.h"
#include "gpu.h"
#include "layer.h"
#include "net.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <random>
#include <string>

namespace {
struct Variant {
    const char* name;
    bool gpu;
    bool fp16Math;
    const char* fp32Layers;  // comma separated layer types kept in fp32 math
    bool gemmAsConv;         // the app's GemmAsConvolution in place of ncnn's Gemm
    bool before;             // the description as it was, not the app's simplified one
};

ncnn::Mat picture(int size) {
    ncnn::Mat in(size, size, 3);
    std::mt19937 rng(1);
    std::normal_distribution<float> noise(0.f, 0.08f);
    for (int c = 0; c < 3; c++) {
        float* p = in.channel(c);
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                float v = 0.3f + 0.4f * x / size + 0.1f * c;
                if ((x / 40 + y / 40) % 2) v += 0.15f;
                const int dx = x - size / 2, dy = y - size / 3;
                if (dx * dx + dy * dy < size * size / 16) v = 0.85f - 0.2f * c;
                p[y * size + x] = std::clamp(v + noise(rng), 0.f, 1.f);
            }
        }
    }
    return in;
}

const char* beforeParam = nullptr;

bool load(ncnn::Net& net, const Variant& v, const char* param, const char* bin) {
    if (v.before) param = beforeParam;
    net.opt.use_vulkan_compute = v.gpu;
    net.opt.use_subgroup_ops = false;  // as the app: wrong values on the Adreno 642L
    net.opt.use_fp16_packed = true;
    net.opt.use_fp16_storage = true;
    net.opt.use_fp16_arithmetic = v.fp16Math;
    net.opt.num_threads = 4;
    if (v.gemmAsConv) net.register_custom_layer("Gemm", photograin::GemmAsConvolution::create, photograin::GemmAsConvolution::destroy);
    if (net.load_param(param) != 0) return false;
    const std::string keep = std::string(",") + v.fp32Layers + ",";
    for (ncnn::Layer* layer : net.layers()) {
        if (keep.find("," + layer->type + ",") != std::string::npos) layer->featmask |= 1;
    }
    return net.load_model(bin) == 0;
}

/** Best time of [reps] runs after a first one, which also sets up the pipelines. */
double run(const Variant& v, const char* param, const char* bin, int size, int reps, ncnn::Mat* keep) {
    ncnn::Net net;
    if (!load(net, v, param, bin)) {
        printf("cannot load the model\n");
        exit(1);
    }
    const ncnn::Mat in = picture(size);
    double best = 1e9;
    for (int r = 0; r <= reps; r++) {
        const auto t0 = std::chrono::steady_clock::now();
        ncnn::Extractor ex = net.create_extractor();
        ex.input("in0", in);
        ncnn::Mat out;
        if (ex.extract("out0", out) != 0) {
            printf("inference failed\n");
            exit(1);
        }
        const double t = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
        if (r > 0 || reps == 0) best = std::min(best, t);
        if (keep && r == reps) *keep = out.clone();
    }
    return best;
}

void difference(const ncnn::Mat& a, const ncnn::Mat& b, double* max, double* mean) {
    *max = 0;
    *mean = 0;
    for (int c = 0; c < 3; c++) {
        const float* p = a.channel(c);
        const float* q = b.channel(c);
        for (int i = 0; i < a.w * a.h; i++) {
            double d = std::fabs(p[i] - q[i]) * 255;
            if (std::isnan(d)) d = 1e9;
            *max = std::max(*max, d);
            *mean += d;
        }
    }
    *mean /= 3.0 * a.w * a.h;
}
}  // namespace

int main(int argc, char** argv) {
    if (argc < 4) return 1;
    beforeParam = argv[3];
    const char* param = argv[1];
    const char* bin = argv[2];
    printf("GPU: %s\n", ncnn::get_gpu_count() ? ncnn::get_gpu_info(0).device_name() : "none");
    const Variant now = {"before: fp16 storage, fp32 math", true, false, "", false, true};
    const Variant conv = {"Gemm as convolution", true, false, "", true, true};
    const Variant both = {"Gemm as convolution, fewer Reshape", true, false, "", true, false};
    if (argc > 4 && strcmp(argv[4], "prof") == 0) {
        for (const Variant* v : {&now, &both}) {
            ncnn::Net net;
            if (!load(net, *v, param, bin)) return 1;
            const ncnn::Mat in = picture(256);
            for (int r = 0; r < 2; r++) {
                if (r == 1) fprintf(stderr, "=== profile %s\n", v->name);
                ncnn::Extractor ex = net.create_extractor();
                ex.input("in0", in);
                ncnn::Mat out;
                ex.extract("out0", out);
            }
            fprintf(stderr, "=== end\n");
        }
        ncnn::destroy_gpu_instance();
        return 0;
    }
    ncnn::Mat reference;
    const double cpu = run({"cpu fp32", false, false, "", false, true}, param, bin, 256, 0, &reference);
    printf("%-44s %6.2f s\n", "CPU fp32, 4 threads (reference)", cpu);
    {
        ncnn::Mat simplified;
        const double t = run({"cpu fp32", false, false, "", false, false}, param, bin, 256, 0, &simplified);
        double max, mean;
        difference(simplified, reference, &max, &mean);
        printf("%-44s %6.2f s  max %.4f mean %.5f levels of 255\n", "CPU fp32, fewer Reshape", t, max, mean);
    }
    fflush(stdout);
    const Variant variants[] = {
        now,
        conv,
        both,
    };
    for (const Variant& v : variants) {
        ncnn::Mat out;
        const double t = run(v, param, bin, 256, 2, &out);
        double max, mean;
        difference(out, reference, &max, &mean);
        printf("%-44s %6.2f s  max %.2f mean %.3f levels of 255\n", v.name, t, max, mean);
        fflush(stdout);
    }
    ncnn::destroy_gpu_instance();
    return 0;
}
