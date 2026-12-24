// SPDX-License-Identifier: GPL-3.0-or-later
#include "raw_decoder.h"

#include <cstring>

#include "dng_opcodes.h"

namespace photograin {

namespace {

/** Converts a float to binary16 with round-to-nearest; inputs here are always in 0..1. */
uint16_t toHalf(float f) {
    uint32_t x;
    std::memcpy(&x, &f, sizeof x);
    const uint32_t sign = (x >> 16) & 0x8000u;
    const int exp = static_cast<int>((x >> 23) & 0xffu) - 127 + 15;
    uint32_t mant = x & 0x7fffffu;
    if (exp <= 0) {
        if (exp < -10) return static_cast<uint16_t>(sign);
        mant |= 0x800000u;
        const int shift = 14 - exp;
        uint32_t h = mant >> shift;
        if ((mant >> (shift - 1)) & 1u) ++h;
        return static_cast<uint16_t>(sign | h);
    }
    if (exp >= 31) return static_cast<uint16_t>(sign | 0x7c00u);
    uint32_t h = sign | (static_cast<uint32_t>(exp) << 10) | (mant >> 13);
    if (mant & 0x1000u) ++h;  // carries into the exponent correctly when the mantissa overflows
    return static_cast<uint16_t>(h);
}

/** 16-bit sample -> half float of sample / 65535, built once. */
const std::vector<uint16_t>& halfTable() {
    static const std::vector<uint16_t> table = [] {
        std::vector<uint16_t> t(65536);
        for (size_t i = 0; i < t.size(); ++i) t[i] = toHalf(static_cast<float>(i) / 65535.0f);
        return t;
    }();
    return table;
}

/** The OpcodeList2 and OpcodeList3 corrections of a DNG; empty for other files or bad lists. */
DngOpcodes readOpcodes(const LibRaw& raw) {
    DngOpcodes opcodes;
    const libraw_dng_levels_t& levels = raw.imgdata.color.dng_levels;
    for (int list = 2; list <= 3; ++list) {
        const libraw_dng_rawopcode_t& op = levels.rawopcodes[list - 1];
        DngOpcodes one;
        if (op.data != nullptr && op.len > 0 &&
            one.parse(static_cast<const uint8_t*>(op.data), op.len, list)) {
            for (auto& m : one.gainMaps) opcodes.gainMaps.push_back(std::move(m));
            for (auto& m : one.rgbGainMaps) opcodes.rgbGainMaps.push_back(std::move(m));
            for (auto& v : one.vignettes) opcodes.vignettes.push_back(v);
            for (auto& w : one.warps) opcodes.warps.push_back(std::move(w));
        }
    }
    return opcodes;
}

}  // namespace

RawDecoder::RawDecoder() : raw_(new RawProcessor()) {}

RawDecoder::~RawDecoder() { releaseImage(); }

void RawDecoder::releaseImage() {
    if (image_ != nullptr) {
        LibRaw::dcraw_clear_mem(image_);
        image_ = nullptr;
    }
}

int RawDecoder::openFile(const char* path) { return raw_->open_file(path); }

int RawDecoder::openBuffer(const void* data, size_t size) { return raw_->open_buffer(data, size); }

int RawDecoder::probe(RawInfo* info) {
    raw_->imgdata.params.user_flip = 0;
    int flip = raw_->imgdata.sizes.flip;
    int ret = raw_->adjust_sizes_info_only();
    if (ret != LIBRAW_SUCCESS) return ret;
    info->width = raw_->imgdata.sizes.iwidth;
    info->height = raw_->imgdata.sizes.iheight;
    info->flip = flip;
    info->make = raw_->imgdata.idata.make;
    info->model = raw_->imgdata.idata.model;
    info->lens = raw_->imgdata.lens.Lens[0] ? raw_->imgdata.lens.Lens : raw_->imgdata.lens.makernotes.Lens;
    info->focal = raw_->imgdata.other.focal_len;
    info->aperture = raw_->imgdata.other.aperture;
    info->correctsLens = readOpcodes(*raw_).correctsDistortion();
    return LIBRAW_SUCCESS;
}

void RawDecoder::colorInfo(RawColorInfo* info) const {
    const libraw_colordata_t& color = raw_->imgdata.color;
    info->colors = raw_->imgdata.idata.colors;
    // Normalizes R, G, B multipliers to green = 1; zeros when they are missing.
    auto normalized = [](float r, float g, float b, float* out) {
        if (r <= 0 || g <= 0 || b <= 0) return false;
        out[0] = r / g;
        out[1] = 1;
        out[2] = b / g;
        return true;
    };
    normalized(color.pre_mul[0], color.pre_mul[1], color.pre_mul[2], info->daylight);
    if (!normalized(color.cam_mul[0], color.cam_mul[1], color.cam_mul[2], info->asShot)) {
        for (int i = 0; i < 3; ++i) info->asShot[i] = info->daylight[i];
    }
    for (int r = 0; r < 3; ++r) {
        for (int c = 0; c < 3; ++c) info->rgbCam[r * 3 + c] = color.rgb_cam[r][c];
    }
    const int presets[6] = {
        LIBRAW_WBI_Daylight, LIBRAW_WBI_Cloudy, LIBRAW_WBI_Shade,
        LIBRAW_WBI_Tungsten, LIBRAW_WBI_Fluorescent, LIBRAW_WBI_Flash,
    };
    for (int i = 0; i < 6; ++i) {
        const int* wb = color.WB_Coeffs[presets[i]];
        normalized(static_cast<float>(wb[0]), static_cast<float>(wb[1]), static_cast<float>(wb[2]), info->presets[i]);
    }
}

int RawDecoder::develop(bool halfSize, bool autoBright, const DevelopOptions& options) {
    releaseImage();
    libraw_output_params_t& p = raw_->imgdata.params;
    p.user_flip = 0;        // orientation is applied later, on the GPU
    p.output_bps = 16;
    p.output_color = 7;     // DCI-P3 primaries, D65 white: with the sRGB curve below this is Display P3
    p.gamm[0] = 1 / 2.4;    // sRGB transfer curve
    p.gamm[1] = 12.92;
    p.use_camera_wb = 1;
    p.half_size = halfSize ? 1 : 0;
    p.user_qual = 3;        // AHD where RCD and AMaZE do not apply (X-Trans, unusual sensors)
    p.highlight = 2;        // blend clipped channels instead of tinting them magenta, unless prepare() reconstructs them
    // Auto brightness clips the brightest 0.2% instead of 1%, keeping more highlight detail.
    p.auto_bright_thr = 0.002f;
    p.no_auto_bright = autoBright ? 0 : 1;

    int ret = raw_->unpack();
    if (ret != LIBRAW_SUCCESS) return ret;
    const DngOpcodes opcodes = readOpcodes(*raw_);
    applyLensShading(opcodes);
    raw_->prepare(options, halfSize);
    ret = raw_->dcraw_process();
    if (ret != LIBRAW_SUCCESS) return ret;
    image_ = raw_->dcraw_make_mem_image(&ret);
    if (image_ == nullptr) return ret != LIBRAW_SUCCESS ? ret : LIBRAW_UNSPECIFIED_ERROR;
    // The intermediate buffers are no longer needed; free them before the caller allocates its copy.
    raw_->recycle();
    if (image_->type != LIBRAW_IMAGE_BITMAP || image_->bits != 16 ||
        (image_->colors != 1 && image_->colors != 3)) {
        releaseImage();
        return LIBRAW_FILE_UNSUPPORTED;
    }
    applyWarps(opcodes, reinterpret_cast<uint16_t*>(image_->data), image_->width, image_->height, image_->colors);
    return LIBRAW_SUCCESS;
}

void RawDecoder::applyLensShading(const DngOpcodes& opcodes) {
    libraw_rawdata_t& rd = raw_->imgdata.rawdata;
    const libraw_colordata_t& color = raw_->imgdata.color;
    // Phones' DNGs are Bayer data; linear DNGs with gain maps are rare and left as they are.
    if (rd.raw_image == nullptr || raw_->imgdata.idata.filters == 0 ||
        (opcodes.gainMaps.empty() && opcodes.rgbGainMaps.empty() && opcodes.vignettes.empty())) {
        return;
    }
    const libraw_image_sizes_t& sizes = raw_->imgdata.sizes;
    CfaImage image;
    image.data = rd.raw_image;
    image.pitch = sizes.raw_pitch / sizeof(uint16_t);
    image.top = sizes.top_margin;
    image.left = sizes.left_margin;
    image.width = sizes.width;
    image.height = sizes.height;
    LibRaw* raw = raw_.get();
    image.color = [raw](int row, int col) { return raw->COLOR(row, col); };
    image.black = [raw, &color](int row, int col) {
        // Black is the sum of a global level, a per-color level and a repeating pattern.
        float black = static_cast<float>(color.black);
        const int c = raw->COLOR(row, col);
        if (c >= 0 && c < 4) black += static_cast<float>(color.cblack[c]);
        const unsigned rows = color.cblack[4], cols = color.cblack[5];
        if (rows > 0 && cols > 0 && 6 + rows * cols <= LIBRAW_CBLACK_SIZE) {
            black += static_cast<float>(color.cblack[6 + (row % rows) * cols + col % cols]);
        }
        return black;
    };
    applyCfaCorrections(opcodes, image);
}

int RawDecoder::developedWidth() const { return image_ != nullptr ? image_->width : 0; }

int RawDecoder::developedHeight() const { return image_ != nullptr ? image_->height : 0; }

void RawDecoder::copyRgbaHalf(uint16_t* dst, size_t stride) const {
    if (image_ == nullptr) return;
    const std::vector<uint16_t>& half = halfTable();
    const int w = image_->width;
    const int h = image_->height;
    const int colors = image_->colors;
    const uint16_t one = toHalf(1.0f);
    const auto* src = reinterpret_cast<const uint16_t*>(image_->data);
    for (int y = 0; y < h; ++y) {
        auto* row = reinterpret_cast<uint16_t*>(reinterpret_cast<uint8_t*>(dst) + stride * y);
        for (int x = 0; x < w; ++x, src += colors, row += 4) {
            row[0] = half[src[0]];
            row[1] = half[src[colors == 3 ? 1 : 0]];
            row[2] = half[src[colors == 3 ? 2 : 0]];
            row[3] = one;
        }
    }
}

int RawDecoder::thumbnail(std::vector<uint8_t>* jpeg) {
    int ret = raw_->unpack_thumb();
    if (ret != LIBRAW_SUCCESS) return ret;
    if (raw_->imgdata.thumbnail.tformat != LIBRAW_THUMBNAIL_JPEG) return LIBRAW_NO_THUMBNAIL;
    libraw_processed_image_t* thumb = raw_->dcraw_make_mem_thumb(&ret);
    if (thumb == nullptr) return ret != LIBRAW_SUCCESS ? ret : LIBRAW_NO_THUMBNAIL;
    jpeg->assign(thumb->data, thumb->data + thumb->data_size);
    LibRaw::dcraw_clear_mem(thumb);
    return LIBRAW_SUCCESS;
}

const char* RawDecoder::errorMessage(int code) { return libraw_strerror(code); }

}  // namespace photograin
