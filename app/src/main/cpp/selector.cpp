// SPDX-License-Identifier: GPL-3.0-or-later
#include "selector.h"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "net.h"
#include "ncnn_cpu.h"
#include "run_memory.h"

namespace photograin {

namespace {

constexpr int kEmbed = 256;
constexpr int kFeatures = kEmbed / 2;
constexpr int kGrid = 64;  // the encoder's output is kGrid x kGrid cells
constexpr float kPi = 3.14159265358979f;
constexpr float kMean[3] = {123.675f, 116.28f, 103.53f};
constexpr float kStd[3] = {58.395f, 57.12f, 57.375f};

std::unique_ptr<ncnn::Net> newNet() {
    auto net = std::make_unique<ncnn::Net>();
    net->opt.use_vulkan_compute = false;
    net->opt.use_fp16_packed = false;
    net->opt.use_fp16_storage = false;
    net->opt.use_fp16_arithmetic = false;
    net->opt.use_bf16_storage = false;
    useSafeCpuKernels(*net);
    return net;
}

bool loadNet(ncnn::Net* net, const std::string& param, const std::vector<unsigned char>& model, std::string* error) {
    if (net->load_param_mem(param.c_str()) != 0) {
        *error = "Cannot read the model description";
        return false;
    }
    if (net->load_model(model.data()) == 0) {
        *error = "Cannot read the model weights";
        return false;
    }
    return true;
}

}  // namespace

Selector::Selector() = default;

Selector::~Selector() {
    embedding_.release();
    features0_.release();
    features1_.release();
    encoder_.reset();
    decoder_.reset();
}

bool Selector::setPrompt(const std::vector<unsigned char>& prompt, std::string* error) {
    if (prompt.size() != (2 * kFeatures + 5 * kEmbed) * sizeof(float)) {
        *error = "The prompt weights have the wrong size";
        return false;
    }
    frequencies_.resize(2 * kFeatures);
    embeddings_.resize(5 * kEmbed);
    std::memcpy(frequencies_.data(), prompt.data(), frequencies_.size() * sizeof(float));
    std::memcpy(embeddings_.data(), prompt.data() + frequencies_.size() * sizeof(float), embeddings_.size() * sizeof(float));

    // The position encoding of the center of every cell, as the decoder was traced to take it.
    densePe_.create(kGrid, kGrid, kEmbed);
    for (int y = 0; y < kGrid; y++) {
        for (int x = 0; x < kGrid; x++) {
            float u = 2.f * (x + 0.5f) / kGrid - 1.f;
            float v = 2.f * (y + 0.5f) / kGrid - 1.f;
            for (int f = 0; f < kFeatures; f++) {
                float a = 2.f * kPi * (u * frequencies_[f] + v * frequencies_[kFeatures + f]);
                densePe_.channel(f)[y * kGrid + x] = std::sin(a);
                densePe_.channel(kFeatures + f)[y * kGrid + x] = std::cos(a);
            }
        }
    }
    return true;
}

bool Selector::load(const std::string& encoderParam, std::vector<unsigned char> encoderModel,
                    const std::string& decoderParam, std::vector<unsigned char> decoderModel,
                    const std::vector<unsigned char>& prompt, std::string* error) {
    sam2_ = false;
    if (!setPrompt(prompt, error)) return false;
    encoderModel_ = std::move(encoderModel);
    decoderModel_ = std::move(decoderModel);
    encoder_ = newNet();
    decoder_ = newNet();
    if (!loadNet(encoder_.get(), encoderParam, encoderModel_, error)) return false;
    if (!loadNet(decoder_.get(), decoderParam, decoderModel_, error)) return false;
    return true;
}

bool Selector::loadSam2(const std::string& encoderParamPath, const std::string& encoderModelPath,
                        const std::string& decoderParamPath, const std::string& decoderModelPath,
                        const std::vector<unsigned char>& prompt, std::string* error) {
    sam2_ = true;
    if (!setPrompt(prompt, error)) return false;
    encoderModel_.clear();
    decoderModel_.clear();
    encoder_ = newNet();
    decoder_ = newNet();
    // As for the subject packs (see segmenter.cpp): no sgemm work buffers, and activations
    // stored as fp16 where the CPU has it (ARM), still computed in fp32.
    for (ncnn::Net* net : {encoder_.get(), decoder_.get()}) {
        net->opt.use_sgemm_convolution = false;
        net->opt.use_fp16_storage = true;
        net->opt.use_fp16_packed = true;
    }
    if (encoder_->load_param(encoderParamPath.c_str()) != 0 || decoder_->load_param(decoderParamPath.c_str()) != 0) {
        *error = "Cannot read the model description";
        return false;
    }
    if (encoder_->load_model(encoderModelPath.c_str()) != 0 || decoder_->load_model(decoderModelPath.c_str()) != 0) {
        *error = "Cannot read the model weights";
        return false;
    }
    return true;
}

bool Selector::encode(const uint8_t* rgba, int w, int h, int stride, std::string* error) {
    if (!encoder_) {
        *error = "Model not loaded";
        return false;
    }
    if (w < 1 || h < 1 || w > kSize || h > kSize) {
        *error = "The image has the wrong size";
        return false;
    }
    ncnn::Mat in;
    if (sam2_) {
        // Stretched over the whole square, as SAM2ImagePredictor does, then normalized.
        in = ncnn::Mat::from_pixels_resize(rgba, ncnn::Mat::PIXEL_RGBA2RGB, w, h, stride, kSize, kSize);
        for (int c = 0; c < 3; c++) {
            float* p = in.channel(c);
            for (int i = 0; i < kSize * kSize; i++) p[i] = (p[i] - kMean[c]) / kStd[c];
        }
    } else {
        // Normalized as the model was trained, in the top left corner; zero (the mean) elsewhere.
        in.create(kSize, kSize, 3);
        in.fill(0.f);
        for (int c = 0; c < 3; c++) {
            float* p = in.channel(c);
            for (int y = 0; y < h; y++) {
                const uint8_t* row = rgba + static_cast<size_t>(y) * stride;
                for (int x = 0; x < w; x++) p[y * kSize + x] = (row[x * 4 + c] - kMean[c]) / kStd[c];
            }
        }
    }
    RunMemory memory(*encoder_);
    ncnn::Extractor ex = encoder_->create_extractor();
    memory.attach(ex);
    ex.input("in0", in);
    ncnn::Mat out;
    ncnn::Mat f0, f1;
    bool ok = ex.extract("out0", out) == 0 && out.w == kGrid && out.h == kGrid && out.c == kEmbed;
    if (ok && sam2_) {
        ok = ex.extract("out1", f0) == 0 && f0.w == 4 * kGrid && f0.h == 4 * kGrid && f0.c == 32 &&
             ex.extract("out2", f1) == 0 && f1.w == 2 * kGrid && f1.h == 2 * kGrid && f1.c == 64;
    }
    if (!ok) {
        embedding_.release();
        features0_.release();
        features1_.release();
        *error = "Inference failed";
        return false;
    }
    // Clones: the run's memory goes when it ends (extract gives fp32 whatever the storage).
    embedding_ = out.clone();
    // MobileSAM's masks cover the padded square, the image only its top left.
    maskW_ = sam2_ ? kMaskSize : std::max(1, w * kMaskSize / kSize);
    maskH_ = sam2_ ? kMaskSize : std::max(1, h * kMaskSize / kSize);
    if (sam2_) {
        features0_ = f0.clone();
        features1_ = f1.clone();
    }
    return true;
}

bool Selector::select(const float* coords, const int* labels, int n, float* out, std::string* error) {
    if (embedding_.empty()) {
        *error = "No image encoded";
        return false;
    }
    if (n < 1) {
        *error = "No taps";
        return false;
    }
    // One token per tap, then one for "no tap": the model was trained to see it without a box.
    ncnn::Mat tokens(kEmbed, n + 1);
    for (int i = 0; i < n; i++) {
        float* t = tokens.row(i);
        float u = 2.f * (coords[2 * i] + 0.5f) / kSize - 1.f;
        float v = 2.f * (coords[2 * i + 1] + 0.5f) / kSize - 1.f;
        const float* kind = embeddings_.data() + (labels[i] == 1 ? 1 : 0) * kEmbed;
        for (int f = 0; f < kFeatures; f++) {
            float a = 2.f * kPi * (u * frequencies_[f] + v * frequencies_[kFeatures + f]);
            t[f] = std::sin(a) + kind[f];
            t[kFeatures + f] = std::cos(a) + kind[kFeatures + f];
        }
    }
    std::copy_n(embeddings_.data() + 4 * kEmbed, kEmbed, static_cast<float*>(tokens.row(n)));

    RunMemory memory(*decoder_);
    ncnn::Extractor ex = decoder_->create_extractor();
    memory.attach(ex);
    ex.input("in0", embedding_);
    ex.input("in1", tokens);
    ex.input("in2", densePe_);
    if (sam2_) {
        ex.input("in3", features0_);
        ex.input("in4", features1_);
    }
    ncnn::Mat masks, scores;
    if (ex.extract("out0", masks) != 0 || ex.extract("out1", scores) != 0 ||
        masks.w != kMaskSize || masks.h != kMaskSize || masks.c != 4 || scores.w != 4) {
        *error = "Inference failed";
        return false;
    }
    // With more taps the single answer for them is better; one tap is ambiguous.
    int best = n == 1 ? pickWhole(masks, scores) : 0;
    std::copy_n(static_cast<const float*>(masks.channel(best)), kMaskSize * kMaskSize, out);
    return true;
}

int Selector::pickWhole(const ncnn::Mat& masks, const ncnn::Mat& scores) const {
    // One tap gives three answers, from a part (a jacket) to the whole object (the person
    // wearing it), each with a score. The part often scores a little higher, and picking it
    // made a tap on a dark jacket select only the jacket. The largest answer scoring nearly as
    // well wins instead, as long as it is a clean shape: steady when the threshold moves
    // (SAM's stability score), rather than a speckled area spilling over several things, and
    // not most of the photo.
    constexpr float kScoreMargin = 0.15f;
    constexpr float kMinScore = 0.5f;
    constexpr float kMinStability = 0.7f;
    constexpr float kMaxArea = 0.7f;
    int best = 1;
    for (int i = 2; i < 4; i++) if (scores[i] > scores[best]) best = i;
    long areas[4] = {0, 0, 0, 0};
    float stability[4] = {0.f, 0.f, 0.f, 0.f};
    for (int i = 1; i < 4; i++) {
        const float* m = masks.channel(i);
        long inside = 0, firm = 0, loose = 0;
        for (int y = 0; y < maskH_; y++) {
            const float* row = m + y * kMaskSize;
            for (int x = 0; x < maskW_; x++) {
                float v = row[x];
                if (v > 0.f) inside++;
                if (v > 1.f) firm++;
                if (v > -1.f) loose++;
            }
        }
        areas[i] = inside;
        stability[i] = loose > 0 ? static_cast<float>(firm) / loose : 0.f;
    }
    const long total = static_cast<long>(maskW_) * maskH_;
    int pick = best;
    for (int i = 1; i < 4; i++) {
        if (scores[i] < scores[best] - kScoreMargin || scores[i] < kMinScore) continue;
        if (stability[i] < kMinStability || areas[i] > kMaxArea * total) continue;
        if (areas[i] > areas[pick]) pick = i;
    }
    return pick;
}

}  // namespace photograin
