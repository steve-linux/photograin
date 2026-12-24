// SPDX-License-Identifier: GPL-3.0-or-later
// Stitches overlapping shots taken by turning the camera into one panorama. Own code, plain C++
// with no Android dependency, after:
//  - M. Brown, D. G. Lowe, "Automatic Panoramic Image Stitching using Invariant Features"
//    (IJCV 2007): pairwise matching, the rotation-only camera model, bundle adjustment and gain
//    compensation;
//  - E. Rublee et al., "ORB: an efficient alternative to SIFT or SURF" (ICCV 2011) and
//    C. Harris, M. Stephens, "A combined corner and edge detector" (1988): the features;
//  - R. Szeliski, H.-Y. Shum, "Creating full view panoramic image mosaics and environment maps"
//    (SIGGRAPH 1997): the focal length from a homography;
//  - P. J. Burt, E. H. Adelson, "A multiresolution spline with application to image mosaics"
//    (ACM ToG 1983): multi-band blending.
#pragma once

#include <cstdint>
#include <functional>
#include <memory>
#include <vector>

namespace photograin {

/** One shot: RGBA pixels, 8 bits per channel or half floats (0..1), rows [stride] bytes apart. */
struct PanoSource {
    const void* pixels = nullptr;
    int width = 0;
    int height = 0;
    int stride = 0;
    bool half = false;
};

/** Where one shot looks, found by [alignPanorama]. */
struct PanoCamera {
    /** Whether the shot overlaps the others; shots that do not are left out. */
    bool used = false;
    /** Rotation from panorama directions to the shot's own (x right, y down, z forward), row-major. */
    double rotation[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    /** Multiplies the shot's red, green and blue so its exposure matches the others. */
    float gain[3] = {1, 1, 1};
};

struct PanoAlignment {
    /** The focal length shared by every shot, as a fraction of the shot's width. */
    double focal = 0;
    std::vector<PanoCamera> cameras;
    /** The shot the others were chained to. */
    int reference = 0;
    /** Pairs of shots found to overlap. */
    int pairs = 0;
    /** Average distance between matched points after the fit, in pixels of the shot's width / 1000. */
    double error = 0;
};

enum class PanoProjection { SPHERICAL = 0, CYLINDRICAL = 1, PERSPECTIVE = 2 };

/** Size and placement of the stitched panorama, for shots [frameWidth] x [frameHeight]. */
struct PanoLayout {
    PanoProjection projection = PanoProjection::SPHERICAL;
    int frameWidth = 0, frameHeight = 0;
    /** Top-left corner of the panorama, in projected pixels (0 is straight ahead). */
    int x = 0, y = 0;
    int width = 0, height = 0;
    /** Perspective cannot show this wide a view: past about 150 degrees it stretches without end. */
    bool tooWide = false;
    /** Whether the edges are cropped to the largest rectangle that every pixel is covered in. */
    bool cropped = false;
};

/** Reports progress from 0 to 1; returning false cancels. */
using PanoProgress = std::function<bool(float)>;

/**
 * Finds how the shots overlap and where each one looks. [focalHints] are focal lengths as a
 * fraction of the shot's width, from EXIF (0 when unknown). Shots must all have one size.
 * Returns false if cancelled; [result] has fewer than two used cameras when nothing overlapped.
 */
bool alignPanorama(const std::vector<PanoSource>& sources, const std::vector<double>& focalHints,
                   PanoAlignment* result, const PanoProgress& progress);

/**
 * Sizes the panorama for shots of [frameWidth] x [frameHeight] pixels, cropped to the covered
 * rectangle if [crop]. Returns false if there is nothing to stitch.
 */
bool layoutPanorama(const PanoAlignment& alignment, int frameWidth, int frameHeight, PanoProjection projection,
                    bool crop, PanoLayout* layout);

/**
 * Blends the shots into the panorama one at a time, so only one full-size shot needs to be in
 * memory: [add] every used shot, in any order, then [finish].
 */
class PanoBlender {
public:
    PanoBlender(const PanoAlignment& alignment, const PanoLayout& layout);
    ~PanoBlender();
    PanoBlender(const PanoBlender&) = delete;
    PanoBlender& operator=(const PanoBlender&) = delete;

    int width() const;
    int height() const;

    /** Bytes the blender holds for the whole panorama (not counting one shot at a time). */
    static int64_t bytesPerPixel();

    /** Warps shot [index] ([layout] frame size) into the panorama. Returns false if cancelled. */
    bool add(int index, const PanoSource& source, const PanoProgress& progress);

    /**
     * Writes the panorama to [out]: RGBA, 8 bits, opaque, layout width x height, rows [stride]
     * bytes apart. Areas no shot covers (only when not cropped) are filled with the nearby colors.
     */
    bool finish(uint8_t* out, int stride, const PanoProgress& progress);

    /**
     * Instead of [finish], for full precision without a second copy: [collapse] blends the
     * finished panorama, then [row] reads any row of it as width x 3 floats (RGB, unclamped).
     */
    bool collapse(const PanoProgress& progress);
    void row(int y, float* rgb) const;

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

/** Small helpers, exposed for the host test. */
namespace pano {
/** The rotation by [angle] radians about [axis] (unit), row-major. */
void axisAngle(const double axis[3], double angle, double out[9]);
/** The angle between two rotations, in radians. */
double rotationDistance(const double a[9], const double b[9]);
/** The largest axis-aligned rectangle of ones in [mask] ([w] x [h]): x, y, width, height. */
void largestRectangle(const std::vector<uint8_t>& mask, int w, int h, int rect[4]);
}  // namespace pano

}  // namespace photograin
