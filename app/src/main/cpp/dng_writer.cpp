// SPDX-License-Identifier: GPL-3.0-or-later
#include "dng_writer.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

namespace photograin {

namespace {

enum Type : uint16_t { BYTE = 1, ASCII = 2, SHORT = 3, LONG = 4, RATIONAL = 5, UNDEFINED = 7, SRATIONAL = 10 };

struct Entry {
    uint16_t tag;
    uint16_t type;
    uint32_t count;
    std::vector<uint8_t> bytes;  // the value, little-endian
};

void put16(std::vector<uint8_t>& b, uint16_t v) {
    b.push_back(static_cast<uint8_t>(v));
    b.push_back(static_cast<uint8_t>(v >> 8));
}

void put32(std::vector<uint8_t>& b, uint32_t v) {
    for (int i = 0; i < 4; ++i) b.push_back(static_cast<uint8_t>(v >> (8 * i)));
}

void set32(std::vector<uint8_t>& b, size_t at, uint32_t v) {
    for (int i = 0; i < 4; ++i) b[at + i] = static_cast<uint8_t>(v >> (8 * i));
}

class Ifd {
public:
    void shorts(uint16_t tag, std::initializer_list<uint16_t> values) {
        Entry e{tag, SHORT, static_cast<uint32_t>(values.size()), {}};
        for (uint16_t v : values) put16(e.bytes, v);
        entries_.push_back(std::move(e));
    }
    void longs(uint16_t tag, std::initializer_list<uint32_t> values) {
        Entry e{tag, LONG, static_cast<uint32_t>(values.size()), {}};
        for (uint32_t v : values) put32(e.bytes, v);
        entries_.push_back(std::move(e));
    }
    void bytes(uint16_t tag, uint16_t type, const uint8_t* data, size_t size) {
        entries_.push_back(Entry{tag, type, static_cast<uint32_t>(size), std::vector<uint8_t>(data, data + size)});
    }
    void ascii(uint16_t tag, const std::string& text) {
        std::vector<uint8_t> b(text.begin(), text.end());
        b.push_back(0);
        entries_.push_back(Entry{tag, ASCII, static_cast<uint32_t>(b.size()), std::move(b)});
    }
    /** Signed or unsigned rationals with a fixed denominator, plenty for matrices and levels. */
    void rationals(uint16_t tag, bool sign, const double* values, size_t n) {
        Entry e{tag, static_cast<uint16_t>(sign ? SRATIONAL : RATIONAL), static_cast<uint32_t>(n), {}};
        for (size_t i = 0; i < n; ++i) {
            const uint32_t den = 1000000;
            double v = values[i];
            if (!std::isfinite(v)) v = 0;
            if (!sign) v = std::max(v, 0.0);
            // Large values lose fractional digits rather than overflow.
            uint32_t d = den;
            while (d > 1 && std::fabs(v) * d > 2.0e9) d /= 10;
            const long long num = std::llround(v * d);
            put32(e.bytes, sign ? static_cast<uint32_t>(static_cast<int32_t>(num)) : static_cast<uint32_t>(num));
            put32(e.bytes, d);
        }
        entries_.push_back(std::move(e));
    }

    /**
     * Lays out the IFD at [offset] of [file], values that do not fit in four bytes after it.
     * [stripOffsetTag] gets patched with the image's position by the caller.
     */
    size_t write(std::vector<uint8_t>& file, size_t* stripOffsetValue) {
        std::sort(entries_.begin(), entries_.end(), [](const Entry& a, const Entry& b) { return a.tag < b.tag; });
        const size_t start = file.size();
        put16(file, static_cast<uint16_t>(entries_.size()));
        size_t data = start + 2 + entries_.size() * 12 + 4;
        std::vector<uint8_t> extra;
        for (const Entry& e : entries_) {
            put16(file, e.tag);
            put16(file, e.type);
            put32(file, e.count);
            if (e.bytes.size() <= 4) {
                if (e.tag == 273) *stripOffsetValue = file.size();
                std::vector<uint8_t> v = e.bytes;
                v.resize(4, 0);
                file.insert(file.end(), v.begin(), v.end());
            } else {
                put32(file, static_cast<uint32_t>(data + extra.size()));
                extra.insert(extra.end(), e.bytes.begin(), e.bytes.end());
                if (extra.size() & 1) extra.push_back(0);  // values start on word boundaries
            }
        }
        put32(file, 0);  // no next IFD
        file.insert(file.end(), extra.begin(), extra.end());
        return start;
    }

private:
    std::vector<Entry> entries_;
};

/** The TIFF header and IFD for [im]; the pixels follow at the returned size. */
std::vector<uint8_t> dngHeader(const DngImage& im, DngSample sample, size_t imageBytes) {
    const bool isFloat = sample != DngSample::UINT16;
    const uint16_t bits = sample == DngSample::FLOAT ? 32 : 16;

    Ifd ifd;
    ifd.longs(254, {0});  // NewSubfileType: the main image
    ifd.longs(256, {static_cast<uint32_t>(im.width)});
    ifd.longs(257, {static_cast<uint32_t>(im.height)});
    if (im.samples == 3) ifd.shorts(258, {bits, bits, bits}); else ifd.shorts(258, {bits});
    ifd.shorts(259, {1});  // no compression
    ifd.shorts(262, {static_cast<uint16_t>(im.samples == 1 ? 32803 : 34892)});  // CFA or LinearRaw
    ifd.ascii(271, im.make);
    ifd.ascii(272, im.model);
    ifd.longs(273, {0});  // StripOffsets, patched below
    ifd.shorts(274, {static_cast<uint16_t>(std::clamp(im.orientation, 1, 8))});
    ifd.shorts(277, {static_cast<uint16_t>(im.samples)});
    ifd.longs(278, {static_cast<uint32_t>(im.height)});
    ifd.longs(279, {static_cast<uint32_t>(imageBytes)});
    ifd.shorts(284, {1});  // chunky
    ifd.ascii(305, im.software);
    if (isFloat) {
        if (im.samples == 3) ifd.shorts(339, {3, 3, 3}); else ifd.shorts(339, {3});
    }
    if (im.samples == 1) {
        ifd.shorts(33421, {2, 2});
        ifd.bytes(33422, BYTE, im.cfa, 4);
        const uint8_t planeColor[3] = {0, 1, 2};
        ifd.bytes(50710, BYTE, planeColor, 3);
        ifd.shorts(50711, {1});  // rectangular CFA
    }
    // Floating point data needs a 1.4 reader.
    const uint8_t version[4] = {1, 4, 0, 0};
    const uint8_t backward[4] = {1, static_cast<uint8_t>(isFloat ? 4 : 1), 0, 0};
    ifd.bytes(50706, BYTE, version, 4);
    ifd.bytes(50707, BYTE, backward, 4);
    ifd.ascii(50708, im.make + " " + im.model);
    const double black = im.black;
    ifd.rationals(50714, false, &black, 1);
    // WhiteLevel is an integer even for floating point samples, which are therefore kept in 0..1.
    ifd.longs(50717, {static_cast<uint32_t>(std::clamp(std::lround(im.white), 1L, 65535L))});
    ifd.rationals(50721, true, im.colorMatrix, 9);
    ifd.rationals(50728, false, im.asShotNeutral, 3);
    ifd.rationals(50730, true, &im.baselineExposure, 1);
    ifd.shorts(50778, {21});  // CalibrationIlluminant1: D65
    if (!im.opcodeList2.empty()) ifd.bytes(51009, UNDEFINED, im.opcodeList2.data(), im.opcodeList2.size());
    if (!im.opcodeList3.empty()) ifd.bytes(51022, UNDEFINED, im.opcodeList3.data(), im.opcodeList3.size());

    std::vector<uint8_t> file = {'I', 'I', 42, 0, 8, 0, 0, 0};
    size_t stripOffset = 0;
    ifd.write(file, &stripOffset);
    while (file.size() % 4) file.push_back(0);
    set32(file, stripOffset, static_cast<uint32_t>(file.size()));
    return file;
}

bool validSize(const DngImage& im, DngSample sample, size_t* imageBytes) {
    if (im.width <= 0 || im.height <= 0 || (im.samples != 1 && im.samples != 3)) return false;
    const size_t count = size_t(im.width) * im.height * im.samples;
    *imageBytes = count * (sample == DngSample::FLOAT ? 4 : 2);
    // TIFF offsets are 32 bits.
    return *imageBytes < (size_t(1) << 32) - (size_t(1) << 20);
}

}  // namespace

bool writeDngRows(std::FILE* file, const DngImage& im, DngSample sample,
                  const std::function<void(int y, uint8_t* bytes)>& row) {
    size_t imageBytes;
    if (file == nullptr || !validSize(im, sample, &imageBytes)) return false;
    const std::vector<uint8_t> header = dngHeader(im, sample, imageBytes);
    if (std::fwrite(header.data(), 1, header.size(), file) != header.size()) return false;
    std::vector<uint8_t> bytes(imageBytes / im.height);
    for (int y = 0; y < im.height; ++y) {
        row(y, bytes.data());
        if (std::fwrite(bytes.data(), 1, bytes.size(), file) != bytes.size()) return false;
    }
    return std::fflush(file) == 0;
}

std::vector<uint8_t> encodeDng(const DngImage& im) {
    const bool isFloat = !im.dataFloat.empty();
    const DngSample sample = isFloat ? DngSample::FLOAT : im.halfFloat ? DngSample::HALF : DngSample::UINT16;
    size_t imageBytes;
    if (!validSize(im, sample, &imageBytes)) return {};
    const size_t count = size_t(im.width) * im.height * im.samples;
    if (isFloat ? im.dataFloat.size() != count : im.data16.size() != count) return {};
    std::vector<uint8_t> file = dngHeader(im, sample, imageBytes);
    const size_t at = file.size();
    file.resize(at + imageBytes);
    // Little-endian hosts (every Android ABI) store the samples as the file wants them.
    std::memcpy(file.data() + at, isFloat ? static_cast<const void*>(im.dataFloat.data())
                                          : static_cast<const void*>(im.data16.data()), imageBytes);
    return file;
}

bool writeDng(const char* path, const DngImage& image) {
    const std::vector<uint8_t> bytes = encodeDng(image);
    if (bytes.empty()) return false;
    FILE* f = std::fopen(path, "wb");
    if (f == nullptr) return false;
    const bool ok = std::fwrite(bytes.data(), 1, bytes.size(), f) == bytes.size();
    return std::fclose(f) == 0 && ok;
}

}  // namespace photograin
