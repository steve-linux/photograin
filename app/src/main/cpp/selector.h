// SPDX-License-Identifier: GPL-3.0-or-later
// Object selection with ncnn: MobileSAM (bundled) or SAM 2.1 (model packs). Portable C++: no
// Android dependency.
#pragma once

#include <memory>
#include <string>
#include <vector>

#include "mat.h"

namespace ncnn {
class Net;
}

namespace photograin {

class Selector {
public:
    /** The long edge of the image the encoder sees; it is padded to a square of this side. */
    static constexpr int kSize = 1024;
    /** The side of the square of mask values the decoder returns, over the padded image. */
    static constexpr int kMaskSize = 256;

    Selector();
    ~Selector();

    /**
     * Loads the encoder and decoder from memory, with [prompt] the weights that turn taps into
     * the decoder's input: the 2 x 128 random frequencies of the position encoding, then the
     * 256 values for a left-out tap, an included one, two box corners and no tap, as
     * little-endian floats. They run on the CPU in fp32.
     */
    bool load(const std::string& encoderParam, std::vector<unsigned char> encoderModel,
              const std::string& decoderParam, std::vector<unsigned char> decoderModel,
              const std::vector<unsigned char>& prompt, std::string* error);

    /**
     * Loads SAM 2.1 from the files of a model pack: encoder and decoder, and [prompt] as for
     * [load]. Its encoder sees the image stretched to a kSize square and also returns the two
     * finer feature maps its decoder takes; taps are then in pixels of that square, and the
     * masks cover all of it. Activations are kept in fp16 where the CPU has it, to save memory.
     */
    bool loadSam2(const std::string& encoderParamPath, const std::string& encoderModelPath,
                  const std::string& decoderParamPath, const std::string& decoderModelPath,
                  const std::vector<unsigned char>& prompt, std::string* error);

    /**
     * Reads an RGBA image whose long edge is at most kSize, upright; later [select] calls
     * look at it. This is the slow part: seconds on a phone. MobileSAM sees it in the top left
     * corner of the kSize square, SAM 2.1 stretched over all of it.
     */
    bool encode(const uint8_t* rgba, int w, int h, int stride, std::string* error);

    /**
     * The object at the [n] taps of [coords] (x, y pairs in pixels of the kSize square),
     * included where [labels] is 1 and left out where it is 0. [out] receives kMaskSize
     * squared values, positive on the object.
     */
    bool select(const float* coords, const int* labels, int n, float* out, std::string* error);

private:
    bool setPrompt(const std::vector<unsigned char>& prompt, std::string* error);
    /** Which of the decoder's answers 1 to 3 a single tap gets: see the definition. */
    int pickWhole(const ncnn::Mat& masks, const ncnn::Mat& scores) const;

    bool sam2_ = false;
    std::unique_ptr<ncnn::Net> encoder_;
    std::unique_ptr<ncnn::Net> decoder_;
    // ncnn reads weights in place, so they must outlive the nets.
    std::vector<unsigned char> encoderModel_;
    std::vector<unsigned char> decoderModel_;
    std::vector<float> frequencies_;  // 2 x 128
    std::vector<float> embeddings_;   // 5 x 256
    ncnn::Mat densePe_;               // the position encoding of every embedding cell
    ncnn::Mat embedding_;             // the encoded image, empty until encode()
    ncnn::Mat features0_;             // SAM 2.1's finer feature maps: 32 x 256 x 256
    ncnn::Mat features1_;             // and 64 x 128 x 128
    int maskW_ = kMaskSize;           // the part of the mask values the image covers
    int maskH_ = kMaskSize;
};

}  // namespace photograin
