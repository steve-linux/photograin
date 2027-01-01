// SPDX-License-Identifier: GPL-3.0-or-later
// Styles for a whole photo: the AI styles of the styles pack (DCT-Net cartoons, Fast Neural Style
// paintings) with ncnn, the comic filter without a model, and the guided maps that carry a style
// worked out on a small copy of the photo over the photo at any size. Portable C++: no Android
// dependency. docs/MODELS.md says where the models come from.
#pragma once

#include <functional>
#include <memory>
#include <string>
#include <vector>

namespace ncnn {
class Net;
}

namespace photograin {

class Stylizer {
public:
    enum Kind {
        /**
         * DCT-Net (Men et al., SIGGRAPH 2022): a U-Net for BGR in -1..1, fully convolutional, so it
         * can work in tiles, followed by the guided filter of its graph, done here.
         */
        kCartoon = 0,
        /**
         * Fast Neural Style (Johnson et al., 2016) as in pytorch/examples: RGB 0..255 in and out,
         * with instance norms that see the whole picture, so it runs on all of it at once.
         */
        kPainting = 1,
        /**
         * The style prediction network of Magenta's arbitrary style transfer (Ghiasi et al.,
         * 2017, distilled to a MobileNet): a [kCodeImage] square of the style image, RGB 0..1
         * (as interleaved rows, the layout of its TensorFlow graph), to [kCodeSize] floats.
         * Used through [styleCode], not [run].
         */
        kStyleCode = 2,
        /**
         * Magenta's style transfer network: the photo, RGB 0..1 in and out, in the style of the
         * code that [setStyleCode] gave. Its conditional instance norms see the whole picture,
         * so it runs on all of it at once.
         */
        kTransfer = 3,
    };

    /** The side of the style image the style code is worked out from, and the code's length. */
    static constexpr int kCodeImage = 256;
    static constexpr int kCodeSize = 100;

    /** The core of a cartoon tile, and what it sees around it: more than the model's reach. */
    static constexpr int kTile = 512;
    static constexpr int kMargin = 64;

    /** Tile origins covering [n] pixels for the cartoon models, multiples of 4 like the model's grid. */
    static std::vector<int> tileOrigins(int n);

    Stylizer();
    ~Stylizer();

    bool loadFiles(const std::string& paramPath, const std::string& modelPath, Kind kind, bool gpu,
                   std::string* error);

    bool gpu() const { return gpu_; }

    /** Number of model runs [run] makes for a [w] x [h] image. */
    int runCount(int w, int h) const;

    /**
     * The [w] x [h] image of interleaved RGB floats [rgb] (0..1; values outside are clamped) in
     * the style, into [out] (0..1), which may be the same buffer. [progress] is told how many runs
     * are done of how many; returning false stops the work, and run returns false with an empty
     * [error].
     */
    bool run(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
             std::string* error);

    /**
     * The style code ([kCodeSize] floats, into [code]) of [rgb], a [kCodeImage] square of
     * interleaved RGB floats (0..1), for a [kStyleCode] model.
     */
    bool styleCode(const float* rgb, float* code, std::string* error);

    /** The code ([kCodeSize] floats, from [styleCode]) a [kTransfer] model styles the next runs with. */
    void setStyleCode(const float* code) { code_.assign(code, code + kCodeSize); }

private:
    bool runCartoon(const float* rgb, int w, int h, float* out, const std::function<bool(int, int)>& progress,
                    std::string* error);
    bool runPainting(const float* rgb, int w, int h, float* out, std::string* error);
    bool runTransfer(const float* rgb, int w, int h, float* out, std::string* error);

    std::vector<float> code_;
    std::unique_ptr<ncnn::Net> net_;
    Kind kind_ = kCartoon;
    bool gpu_ = false;
};

/**
 * The comic filter, without a model: colours flattened by an edge-preserving smoothing and a
 * soft quantization of the lightness into bands, and dark contour lines where the lightness
 * changes (a difference of Gaussians), after Winnemöller, Olsen and Gooch, «Real-Time Video
 * Abstraction», SIGGRAPH 2006. [lines] (0..1) is how strong the contours are, [colors] (0..1)
 * how many bands there are, from 3 to 12. RGB floats 0..1, [out] may be [rgb].
 */
void comicFilter(const float* rgb, int w, int h, float* out, float lines, float colors);

/**
 * Pop art, without a model: few flat bands of lightness in saturated colours, halftone dots in the
 * shadows, as in a printed comic, and bold contours. [lines] (0..1) is how dark the contours are,
 * [colors] (0..1) how many bands there are, from 2 to 6.
 */
void popArtFilter(const float* rgb, int w, int h, float* out, float lines, float colors);

/**
 * Pixel art, without a model: the picture in square blocks, each of one colour of a small
 * palette. [size] (0..1) is how large the blocks are, from 1/200 to 1/50 of the long side,
 * [colors] (0..1) how many levels each of red, green and blue has, from 2 to 8. Meant to be
 * enlarged with nearest sampling (applyStyleMaps with [nearest]), so the blocks stay sharp.
 */
void pixelArtFilter(const float* rgb, int w, int h, float* out, float size, float colors);

/**
 * Watercolour, without a model: flat washes of colour, lighter than the photo, with pigment
 * gathering along their edges, uneven within and the grain of the paper. [brush] (0..1) is how
 * large the washes are, [paper] (0..1) how strong the paper's grain and the unevenness are.
 */
void watercolorFilter(const float* rgb, int w, int h, float* out, float brush, float paper);

/**
 * Oil painting, without a model: a Kuwahara filter, which turns areas into strokes of one
 * colour with sharp edges, and the relief of thick paint lit from the top left. [brush] (0..1)
 * is how large the strokes are, [relief] (0..1) how much the paint stands out.
 */
void oilPaintFilter(const float* rgb, int w, int h, float* out, float brush, float relief);

/**
 * Maps (as styleMaps gives them) that give [styled] itself, whatever the photo under it: a = 0,
 * b = the styled pixel. For the styles with textures of their own (dots, paper, paint, blocks),
 * which the photo's detail must not show through.
 */
void directMaps(const float* styled, int w, int h, float* maps);

/**
 * The guided filter of He, Sun and Tang (2010) as a map: for each pixel of the [w] x [h] images
 * [guide] (the photo) and [styled] (the photo in a style), per channel, the a and b for which
 * styled ≈ a * guide + b around it (a box of [radius] pixels, [eps] against flat areas), already
 * averaged. [maps] gets 6 floats a pixel: a of R, G, B, then b of R, G, B. Carried to a larger
 * copy of the photo (applyStyleMaps), the style keeps the sharp edges of the larger photo.
 */
void styleMaps(const float* guide, const float* styled, int w, int h, int radius, float eps, float* maps);

/**
 * Applies [maps] ([mw] x [mh], from styleMaps) to the [w] x [h] RGB floats [rgb], in place:
 * pixel (x, y) reads the maps at (x0 + x * sx, y0 + y * sy), in pixels of the maps, bilinearly,
 * and moves towards a * pixel + b by [amount] (0..1). The pixel's values are clamped to 0..1
 * where the style is worked out, as the maps were. With [nearest], each pixel reads the nearest
 * pixel of the maps instead.
 */
void applyStyleMaps(const float* maps, int mw, int mh, float* rgb, int w, int h, double x0, double y0, double sx,
                    double sy, float amount, bool nearest = false);

}  // namespace photograin
