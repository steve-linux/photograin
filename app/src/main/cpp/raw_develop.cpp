// SPDX-License-Identifier: GPL-3.0-or-later
#include "raw_develop.h"

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <thread>
#include <vector>

#include "librtprocess.h"

namespace photograin {

namespace {

/** Output rows per strip. Strips bound the memory to a few dozen MB whatever the sensor size. */
constexpr int kStripRows = 256;
/**
 * Rows read above and below each strip and then thrown away: both algorithms look a few
 * pixels around (RCD about 9, AMaZE about 16), and the strip borders get the plain edge fill.
 */
constexpr int kStripMargin = 32;
/** Highlight reconstruction works on a crop around the clipped areas; above this many pixels it is skipped. */
constexpr int64_t kMaxHighlightPixels = 12'000'000;

const auto kNoProgress = [](double) { return false; };

/** Plain 3x3 averaging of each color, the fallback when a strip cannot be demosaiced properly. */
void bilinear(float* const* raw, int width, int height, const unsigned cfa[2][2], float** red, float** green, float** blue) {
    float** out[3] = {red, green, blue};
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            float sum[3] = {0, 0, 0};
            int count[3] = {0, 0, 0};
            for (int yy = std::max(0, y - 1); yy <= std::min(height - 1, y + 1); ++yy) {
                for (int xx = std::max(0, x - 1); xx <= std::min(width - 1, x + 1); ++xx) {
                    const unsigned c = cfa[yy & 1][xx & 1];
                    sum[c] += raw[yy][xx];
                    ++count[c];
                }
            }
            for (int c = 0; c < 3; ++c) out[c][y][x] = count[c] ? sum[c] / count[c] : 0.f;
            out[cfa[y & 1][x & 1]][y][x] = raw[y][x];
        }
    }
}

}  // namespace

RawProcessor::RawProcessor() : LibRaw(LIBRAW_OPTIONS_NONE) {}

void RawProcessor::prepare(const DevelopOptions& options, bool halfSize) {
    options_ = options;
    // 1 keeps every channel unclipped after white balance, for the reconstruction to work on;
    // 2 is LibRaw's blend toward white.
    imgdata.params.highlight = options.linear ? 0 : options.reconstructHighlights ? 1 : 2;
    imgdata.params.four_color_rgb = 0;
    if (options.linear) {
        imgdata.params.gamm[0] = 1;
        imgdata.params.gamm[1] = 1;
    }
    callbacks.interpolate_bayer_cb = (!halfSize && options.demosaic != Demosaic::AHD) ? &interpolateBayer : nullptr;
    callbacks.post_interpolate_cb = (options.reconstructHighlights && !options.linear) ? &afterInterpolate : nullptr;
}

void RawProcessor::interpolateBayer(void* self) { static_cast<RawProcessor*>(self)->demosaicStrips(); }

void RawProcessor::afterInterpolate(void* self) { static_cast<RawProcessor*>(self)->reconstructHighlights(); }

void RawProcessor::demosaicStrips() {
    const int width = imgdata.sizes.width;
    const int height = imgdata.sizes.height;
    ushort(*image)[4] = imgdata.image;
    // After pre_interpolate() a three-color Bayer sensor keeps both greens in channel 1.
    bool plain = imgdata.idata.colors == 3 && width >= 16 && height >= 16;
    unsigned seen[3] = {0, 0, 0};
    for (int r = 0; r < 2; ++r) {
        for (int c = 0; c < 2; ++c) {
            const int f = FC(r, c);
            if (f > 2) plain = false; else ++seen[f];
        }
    }
    if (!plain || seen[0] != 1 || seen[1] != 2 || seen[2] != 1) {
        ahd_interpolate();
        return;
    }

    const int strips = (height + kStripRows - 1) / kStripRows;
    std::atomic<int> next{0};
    auto worker = [&]() {
        const int rowsMax = kStripRows + 2 * kStripMargin;
        std::vector<float> raw(size_t(rowsMax) * width), red(raw.size()), green(raw.size()), blue(raw.size());
        std::vector<float*> rawRows(rowsMax), redRows(rowsMax), greenRows(rowsMax), blueRows(rowsMax);
        for (int s; (s = next.fetch_add(1)) < strips;) {
            const int y0 = s * kStripRows;
            const int y1 = std::min(height, y0 + kStripRows);
            const int top = std::max(0, y0 - kStripMargin);
            const int bottom = std::min(height, y1 + kStripMargin);
            const int rows = bottom - top;
            for (int i = 0; i < rows; ++i) {
                rawRows[i] = raw.data() + size_t(i) * width;
                redRows[i] = red.data() + size_t(i) * width;
                greenRows[i] = green.data() + size_t(i) * width;
                blueRows[i] = blue.data() + size_t(i) * width;
                const ushort(*src)[4] = image + size_t(top + i) * width;
                for (int x = 0; x < width; ++x) rawRows[i][x] = src[x][FC(top + i, x)];
            }
            unsigned cfa[2][2];
            for (int r = 0; r < 2; ++r) {
                for (int c = 0; c < 2; ++c) cfa[r][c] = static_cast<unsigned>(FC(top + r, c));
            }
            rpError err;
            if (options_.demosaic == Demosaic::AMAZE) {
                err = amaze_demosaic(width, rows, 0, 0, width, rows, rawRows.data(), redRows.data(), greenRows.data(),
                                     blueRows.data(), cfa, kNoProgress, 1.0, 4, 65535.f, 65535.f);
            } else {
                err = rcd_demosaic(width, rows, rawRows.data(), redRows.data(), greenRows.data(), blueRows.data(), cfa,
                                   kNoProgress, 2, false, false);
            }
            if (err != RP_NO_ERROR) {
                // Only on a failed allocation: fill the strip the simple way rather than leave holes.
                bilinear(rawRows.data(), width, rows, cfa, redRows.data(), greenRows.data(), blueRows.data());
            }
            for (int y = y0; y < y1; ++y) {
                const int i = y - top;
                ushort(*dst)[4] = image + size_t(y) * width;
                for (int x = 0; x < width; ++x) {
                    auto clip = [](float v) { return static_cast<ushort>(std::clamp(v + 0.5f, 0.f, 65535.f)); };
                    dst[x][0] = clip(redRows[i][x]);
                    dst[x][1] = clip(greenRows[i][x]);
                    dst[x][2] = clip(blueRows[i][x]);
                    dst[x][3] = 0;
                }
            }
        }
    };
    const int threads = std::clamp(static_cast<int>(std::thread::hardware_concurrency()), 1, std::min(4, strips));
    std::vector<std::thread> pool;
    for (int t = 1; t < threads; ++t) pool.emplace_back(worker);
    worker();
    for (std::thread& t : pool) t.join();
}

void RawProcessor::reconstructHighlights() {
    const int width = imgdata.sizes.iwidth;
    const int height = imgdata.sizes.iheight;
    ushort(*image)[4] = imgdata.image;
    if (imgdata.idata.colors != 3 || image == nullptr || width <= 0 || height <= 0) return;
    // scale_colors() left each channel clipping at 65535 times its share of the largest multiplier.
    float clip[3];
    for (int c = 0; c < 3; ++c) clip[c] = 65535.f * std::clamp(imgdata.color.pre_mul[c], 0.01f, 1.f);
    float chmax[3] = {0, 0, 0};
    int minX = width, minY = height, maxX = -1, maxY = -1;
    for (int y = 0; y < height; ++y) {
        const ushort(*row)[4] = image + size_t(y) * width;
        for (int x = 0; x < width; ++x) {
            bool clipped = false;
            for (int c = 0; c < 3; ++c) {
                chmax[c] = std::max(chmax[c], float(row[x][c]));
                clipped |= row[x][c] >= clip[c] * 0.95f;
            }
            if (clipped) {
                minX = std::min(minX, x);
                maxX = std::max(maxX, x);
                minY = std::min(minY, y);
                maxY = std::max(maxY, y);
            }
        }
    }
    if (maxX < 0) return;  // nothing clipped
    // librtprocess blurs 256 pixels around the clipped area to learn its colors.
    constexpr int margin = 260;
    const int left = std::max(0, minX - margin), top = std::max(0, minY - margin);
    const int right = std::min(width, maxX + margin + 1), bottom = std::min(height, maxY + margin + 1);
    const int w = right - left, h = bottom - top;
    if (int64_t(w) * h > kMaxHighlightPixels) {
        blend_highlights();
        return;
    }
    std::vector<float> red(size_t(w) * h), green(red.size()), blue(red.size());
    std::vector<float*> redRows(h), greenRows(h), blueRows(h);
    for (int i = 0; i < h; ++i) {
        redRows[i] = red.data() + size_t(i) * w;
        greenRows[i] = green.data() + size_t(i) * w;
        blueRows[i] = blue.data() + size_t(i) * w;
        const ushort(*src)[4] = image + size_t(top + i) * width + left;
        for (int x = 0; x < w; ++x) {
            redRows[i][x] = src[x][0];
            greenRows[i][x] = src[x][1];
            blueRows[i][x] = src[x][2];
        }
    }
    if (HLRecovery_inpaint(w, h, redRows.data(), greenRows.data(), blueRows.data(), chmax, clip, kNoProgress) !=
        RP_NO_ERROR) {
        blend_highlights();
        return;
    }
    for (int i = 0; i < h; ++i) {
        ushort(*dst)[4] = image + size_t(top + i) * width + left;
        for (int x = 0; x < w; ++x) {
            dst[x][0] = static_cast<ushort>(std::clamp(redRows[i][x] + 0.5f, 0.f, 65535.f));
            dst[x][1] = static_cast<ushort>(std::clamp(greenRows[i][x] + 0.5f, 0.f, 65535.f));
            dst[x][2] = static_cast<ushort>(std::clamp(blueRows[i][x] + 0.5f, 0.f, 65535.f));
        }
    }
}

}  // namespace photograin
