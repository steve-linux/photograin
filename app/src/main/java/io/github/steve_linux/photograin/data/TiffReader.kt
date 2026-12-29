// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.Mat3
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Reads the first image of a TIFF file: 8 or 16 bits per sample, RGB, gray or palette, in strips
 * or tiles, uncompressed, LZW, Deflate or PackBits, with or without horizontal prediction. That
 * covers the 16-bit TIFFs Photograin exports ([TiffWriter]) and those of most desktop editors and
 * scanners. Android has no TIFF decoder of its own, so without this an exported TIFF could not
 * be opened again.
 *
 * Pixels come out as opaque ARGB rows in [profile]: an embedded RGB ICC profile other than sRGB
 * is converted to Display P3, as Android does for other formats (see [ColorSpaces.workingSpaceFor]).
 * Only the rows and strips a region needs are read, so a large TIFF never has to fit in memory.
 */
class TiffReader private constructor(private val channel: FileChannel, private val scratch: File?) : Closeable {
    private var little = true

    /** A tall compressed strip once decompressed to a file, and which one it is (see [unpack]). */
    private var unpacked: RandomAccessFile? = null
    private var unpackedIndex = -1

    val width: Int
    val height: Int

    /** The EXIF orientation tag (1..8), 1 when the file has none. */
    val orientation: Int

    /** The color space of the decoded rows. */
    val profile: ColorProfile

    private val bits: Int
    private val samples: Int
    private val photometric: Int
    private val compression: Int
    private val predictor: Int
    private val palette: IntArray?
    private val chunkWidth: Int
    private val chunkHeight: Int
    private val tiled: Boolean
    private val offsets: LongArray
    private val counts: LongArray
    private val color: IccConverter?

    init {
        val head = read(0, 8)
        little = when {
            head[0] == 'I'.code.toByte() && head[1] == 'I'.code.toByte() -> true
            head[0] == 'M'.code.toByte() && head[1] == 'M'.code.toByte() -> false
            else -> throw UnsupportedTiff("not a TIFF file")
        }
        if (u16(head, 2) != 42) throw UnsupportedTiff("BigTIFF or not a TIFF file")
        val tags = readIfd(u32(head, 4))
        fun first(tag: Int, default: Long): Long = tags[tag]?.firstOrNull() ?: default

        width = first(TAG_WIDTH, 0).toInt()
        height = first(TAG_HEIGHT, 0).toInt()
        if (width <= 0 || height <= 0) throw UnsupportedTiff("no image size")
        samples = first(TAG_SAMPLES, 1).toInt()
        val bitList = tags[TAG_BITS] ?: longArrayOf(1)
        bits = bitList[0].toInt()
        photometric = first(TAG_PHOTOMETRIC, if (samples >= 3) 2L else 1L).toInt()
        compression = first(TAG_COMPRESSION, 1).toInt()
        predictor = first(TAG_PREDICTOR, 1).toInt()
        orientation = first(TAG_ORIENTATION, 1).toInt().takeIf { it in 1..8 } ?: 1

        if (bitList.any { it.toInt() != bits } || (bits != 8 && bits != 16)) throw UnsupportedTiff("$bits bits per sample")
        if (first(TAG_SAMPLE_FORMAT, 1) != 1L) throw UnsupportedTiff("floating point or signed samples")
        if (first(TAG_PLANAR, 1) != 1L) throw UnsupportedTiff("separate color planes")
        if (predictor != 1 && predictor != 2) throw UnsupportedTiff("predictor $predictor")
        if (compression !in setOf(NONE, LZW, DEFLATE, DEFLATE_OLD, PACKBITS)) throw UnsupportedTiff("compression $compression")
        val needed = when (photometric) {
            WHITE_IS_ZERO, BLACK_IS_ZERO, PALETTE -> 1
            RGB -> 3
            else -> throw UnsupportedTiff("photometric interpretation $photometric")
        }
        if (samples < needed) throw UnsupportedTiff("$samples samples per pixel")

        palette = if (photometric == PALETTE) {
            val map = tags[TAG_COLOR_MAP] ?: throw UnsupportedTiff("palette without colors")
            val n = 1 shl bits
            if (map.size < 3 * n) throw UnsupportedTiff("short palette")
            IntArray(n) { i -> argb(to8(map[i].toInt(), 16), to8(map[n + i].toInt(), 16), to8(map[2 * n + i].toInt(), 16)) }
        } else {
            null
        }

        tiled = tags.containsKey(TAG_TILE_WIDTH)
        if (tiled) {
            chunkWidth = first(TAG_TILE_WIDTH, 0).toInt()
            chunkHeight = first(TAG_TILE_LENGTH, 0).toInt()
            offsets = tags[TAG_TILE_OFFSETS] ?: throw UnsupportedTiff("no tiles")
            counts = tags[TAG_TILE_COUNTS] ?: throw UnsupportedTiff("no tile sizes")
            if (chunkWidth <= 0 || chunkHeight <= 0) throw UnsupportedTiff("no tile size")
            val across = (width + chunkWidth - 1) / chunkWidth
            val down = (height + chunkHeight - 1) / chunkHeight
            if (offsets.size < across.toLong() * down || counts.size < offsets.size) throw UnsupportedTiff("missing tiles")
        } else {
            chunkWidth = width
            chunkHeight = first(TAG_ROWS_PER_STRIP, height.toLong()).coerceIn(1, height.toLong()).toInt()
            offsets = tags[TAG_STRIP_OFFSETS] ?: throw UnsupportedTiff("no strips")
            counts = tags[TAG_STRIP_COUNTS] ?: throw UnsupportedTiff("no strip sizes")
            if (offsets.size < (height + chunkHeight - 1) / chunkHeight || counts.size < offsets.size) throw UnsupportedTiff("missing strips")
        }

        val icc = if (photometric == RGB) iccBytes(tags) else null
        color = icc?.let { IccConverter.from(it, bits) }
        profile = if (color == null) ColorProfile.SRGB else ColorProfile.DISPLAY_P3
    }

    /**
     * Decodes the rectangle [left]..[right] x [top]..[bottom] of the stored pixels (no orientation
     * applied), averaging [sample] x [sample] blocks. [sink] receives each output row in order,
     * ceil(height / sample) rows of ceil(width / sample) ARGB pixels; the array is reused.
     */
    fun decode(left: Int, top: Int, right: Int, bottom: Int, sample: Int, sink: (y: Int, argb: IntArray) -> Unit) {
        require(left in 0 until right && right <= width && top in 0 until bottom && bottom <= height && sample >= 1)
        val regionWidth = right - left
        val outWidth = (regionWidth + sample - 1) / sample
        val out = IntArray(outWidth)
        if (sample == 1) {
            rows(left, top, right, bottom) { y, row -> sink(y - top, row) }
            return
        }
        val sumR = IntArray(outWidth)
        val sumG = IntArray(outWidth)
        val sumB = IntArray(outWidth)
        val n = IntArray(outWidth)
        rows(left, top, right, bottom) { y, row ->
            for (x in 0 until regionWidth) {
                val p = row[x]
                val o = x / sample
                sumR[o] += (p shr 16) and 0xFF
                sumG[o] += (p shr 8) and 0xFF
                sumB[o] += p and 0xFF
                n[o]++
            }
            if ((y - top) % sample == sample - 1 || y == bottom - 1) {
                for (o in 0 until outWidth) {
                    val k = n[o]
                    out[o] = argb((sumR[o] + k / 2) / k, (sumG[o] + k / 2) / k, (sumB[o] + k / 2) / k)
                }
                sink((y - top) / sample, out)
                sumR.fill(0)
                sumG.fill(0)
                sumB.fill(0)
                n.fill(0)
            }
        }
    }

    /** Calls [sink] with each row from [top] to [bottom], pixels [left] to [right], in order. */
    private fun rows(left: Int, top: Int, right: Int, bottom: Int, sink: (y: Int, row: IntArray) -> Unit) {
        val row = IntArray(right - left)
        val bytesPerPixel = samples * bits / 8
        val chunkRowBytes = chunkWidth * bytesPerPixel
        val raw = ByteArray(chunkRowBytes)
        val values = IntArray(chunkWidth * samples)
        val across = (width + chunkWidth - 1) / chunkWidth
        var bandTop = top / chunkHeight * chunkHeight
        while (bandTop < bottom) {
            val bandRows = min(chunkHeight, height - bandTop)
            val first = max(top, bandTop)
            val last = min(bottom, bandTop + bandRows)
            val chunkRow = bandTop / chunkHeight
            if (!tiled) {
                // One strip: its rows stream through one at a time, however tall it is.
                if (first > bandTop) unpack(chunkRow, bandRows * chunkRowBytes.toLong())
                chunkStream(chunkRow, (first - bandTop) * chunkRowBytes.toLong()).use { input ->
                    // Compressed data can only be read from the start of the strip.
                    val skip = if (compression == NONE || chunkRow == unpackedIndex) 0 else first - bandTop
                    repeat(skip) { readRow(input, raw, values) }
                    for (y in first until last) {
                        readRow(input, raw, values)
                        toArgb(values, left, right - left, row, 0)
                        sink(y, row)
                    }
                }
            } else {
                // A row of tiles: decoded together into a band as tall as a tile.
                val tileFirst = left / chunkWidth
                val tileLast = (right - 1) / chunkWidth
                val band = IntArray((last - first) * (right - left))
                for (t in tileFirst..tileLast) {
                    val tileLeft = t * chunkWidth
                    val from = max(left, tileLeft)
                    val to = min(right, tileLeft + chunkWidth)
                    chunkStream(chunkRow * across + t, 0).use { input ->
                        repeat(first - bandTop) { readRow(input, raw, values) }
                        for (y in first until last) {
                            readRow(input, raw, values)
                            toArgb(values, from - tileLeft, to - from, band, (y - first) * (right - left) + (from - left))
                        }
                    }
                }
                for (y in first until last) {
                    System.arraycopy(band, (y - first) * (right - left), row, 0, right - left)
                    sink(y, row)
                }
            }
            bandTop += chunkHeight
        }
    }

    /** Reads one row of a chunk into [values], one int per sample, prediction undone. */
    private fun readRow(input: DataInputStream, raw: ByteArray, values: IntArray) {
        try {
            input.readFully(raw)
        } catch (e: EOFException) {
            // A truncated chunk: what is missing stays black rather than failing the whole photo.
            raw.fill(0)
        }
        if (bits == 8) {
            for (i in values.indices) values[i] = raw[i].toInt() and 0xFF
        } else {
            for (i in values.indices) values[i] = u16(raw, i * 2)
        }
        if (predictor == 2) {
            val mask = if (bits == 8) 0xFF else 0xFFFF
            for (i in samples until values.size) values[i] = (values[i] + values[i - samples]) and mask
        }
    }

    /** [count] pixels from pixel [from] of a row of [values], written as ARGB into [out] at [at]. */
    private fun toArgb(values: IntArray, from: Int, count: Int, out: IntArray, at: Int) {
        val max = if (bits == 8) 0xFF else 0xFFFF
        for (i in 0 until count) {
            val s = (from + i) * samples
            out[at + i] = when (photometric) {
                RGB -> color?.convert(values[s], values[s + 1], values[s + 2])
                    ?: argb(to8(values[s], bits), to8(values[s + 1], bits), to8(values[s + 2], bits))
                PALETTE -> palette!![values[s] and (palette.size - 1)]
                WHITE_IS_ZERO -> to8(max - values[s], bits).let { argb(it, it, it) }
                else -> to8(values[s], bits).let { argb(it, it, it) }
            }
        }
    }

    /**
     * Decompresses strip [index], [bytes] long, to a file, when it is a large one that is being
     * read from the middle: some programs store the whole photo as one compressed strip, which
     * an export would otherwise decompress from its start for every tile. Without room for it on
     * the phone, that is what happens.
     */
    private fun unpack(index: Int, bytes: Long) {
        if (compression == NONE || index == unpackedIndex || bytes < UNPACK_BYTES) return
        if (scratch == null || scratch.usableSpace < 2 * bytes) return
        close()
        val name = runCatching { File.createTempFile("strip", ".tmp", scratch) }.getOrNull() ?: return
        val file = RandomAccessFile(name, "rw")
        // Deleted now, it goes for good when it is closed, even if the app is.
        name.delete()
        try {
            val buffer = ByteArray(64 * 1024)
            chunkStream(index, 0).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    file.write(buffer, 0, n)
                }
            }
            unpacked = file
            unpackedIndex = index
        } catch (e: Exception) {
            // Damaged or no more room: read the slow way, which keeps what can be read.
            file.close()
        }
    }

    /** Frees what was decompressed to a file; the reader can still be used. */
    override fun close() {
        unpacked?.close()
        unpacked = null
        unpackedIndex = -1
    }

    /** The decompressed bytes of chunk [index], from [skip] bytes in when it is not compressed (any more, see [unpack]). */
    private fun chunkStream(index: Int, skip: Long): DataInputStream {
        unpacked?.takeIf { index == unpackedIndex }?.let { file ->
            return DataInputStream(ChannelStream(file.channel, 0, file.length()).also { it.skipTo(skip) })
        }
        val offset = offsets[index]
        val count = counts[index]
        if (offset < 0 || count < 0 || offset + count > channel.size()) throw UnsupportedTiff("chunk $index outside the file")
        val stored = ChannelStream(channel, offset, count)
        val stream: InputStream = when (compression) {
            NONE -> stored.also { it.skipTo(skip) }
            DEFLATE, DEFLATE_OLD -> Inflate(stored)
            LZW -> ByteArrayInputStream(lzw(stored.readBytes(), chunkWidth.toLong() * chunkHeight * samples * bits / 8))
            PACKBITS -> ByteArrayInputStream(packBits(stored.readBytes(), chunkWidth.toLong() * chunkHeight * samples * bits / 8))
            else -> throw UnsupportedTiff("compression $compression")
        }
        return DataInputStream(stream)
    }

    /** Tag -> values of the IFD at [offset]; numbers widened to longs, others as their bytes. */
    private fun readIfd(offset: Long): Map<Int, LongArray> {
        val count = u16(read(offset, 2), 0)
        val entries = read(offset + 2, count * 12)
        val out = HashMap<Int, LongArray>()
        for (i in 0 until count) {
            val p = i * 12
            val tag = u16(entries, p)
            val type = u16(entries, p + 2)
            val n = u32(entries, p + 4)
            val size = when (type) {
                BYTE, ASCII, SBYTE, UNDEFINED -> 1
                SHORT, SSHORT -> 2
                LONG, SLONG, IFD -> 4
                else -> continue
            }
            if (n <= 0 || n > MAX_VALUES) continue
            val bytes = n * size
            val data = if (bytes <= 4) entries.copyOfRange(p + 8, p + 8 + bytes.toInt()) else read(u32(entries, p + 8), bytes.toInt())
            out[tag] = LongArray(n.toInt()) { k ->
                when (size) {
                    1 -> (data[k].toInt() and 0xFF).toLong()
                    2 -> u16(data, k * 2).toLong()
                    else -> u32(data, k * 4)
                }
            }
        }
        return out
    }

    private fun iccBytes(tags: Map<Int, LongArray>): ByteArray? =
        tags[TAG_ICC]?.let { values -> ByteArray(values.size) { values[it].toByte() } }

    private fun read(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset + length > channel.size()) throw UnsupportedTiff("damaged file")
        val buffer = ByteBuffer.allocate(length)
        var at = offset
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, at)
            if (n < 0) throw UnsupportedTiff("damaged file")
            at += n
        }
        return buffer.array()
    }

    private fun u16(b: ByteArray, o: Int): Int = if (little) {
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    } else {
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
    }

    private fun u32(b: ByteArray, o: Int): Long = if (little) {
        u16(b, o).toLong() or (u16(b, o + 2).toLong() shl 16)
    } else {
        (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()
    }

    /** Thrown for a file that is not a TIFF or uses a feature this reader does not have. */
    class UnsupportedTiff(what: String) : IOException("Unsupported TIFF: $what")

    /** Inflates [input], and frees the inflater's native memory when closed: one given from outside is not. */
    private class Inflate(input: InputStream) : InflaterInputStream(input, Inflater(), 64 * 1024) {
        override fun close() {
            super.close()
            inf.end()
        }
    }

    /** Reads [length] bytes of a file from [offset], buffered. */
    private class ChannelStream(private val channel: FileChannel, offset: Long, length: Long) : InputStream() {
        private var position = offset
        private val end = offset + length
        private val buffer = ByteBuffer.allocate(64 * 1024).apply { limit(0) }

        fun skipTo(bytes: Long) {
            position = min(end, position + bytes)
        }

        private fun fill(): Boolean {
            if (buffer.hasRemaining()) return true
            if (position >= end) return false
            buffer.clear()
            buffer.limit(min(buffer.capacity().toLong(), end - position).toInt())
            val n = channel.read(buffer, position)
            buffer.flip()
            if (n <= 0) return false
            position += n
            return true
        }

        override fun read(): Int = if (fill()) buffer.get().toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = min(len, buffer.remaining())
            buffer.get(b, off, n)
            return n
        }
    }

    companion object {
        private const val TAG_WIDTH = 256
        private const val TAG_HEIGHT = 257
        private const val TAG_BITS = 258
        private const val TAG_COMPRESSION = 259
        private const val TAG_PHOTOMETRIC = 262
        private const val TAG_STRIP_OFFSETS = 273
        private const val TAG_ORIENTATION = 274
        private const val TAG_SAMPLES = 277
        private const val TAG_ROWS_PER_STRIP = 278
        private const val TAG_STRIP_COUNTS = 279
        private const val TAG_PLANAR = 284
        private const val TAG_PREDICTOR = 317
        private const val TAG_COLOR_MAP = 320
        private const val TAG_TILE_WIDTH = 322
        private const val TAG_TILE_LENGTH = 323
        private const val TAG_TILE_OFFSETS = 324
        private const val TAG_TILE_COUNTS = 325
        private const val TAG_SAMPLE_FORMAT = 339
        private const val TAG_ICC = 34675

        private const val BYTE = 1
        private const val ASCII = 2
        private const val SHORT = 3
        private const val LONG = 4
        private const val SBYTE = 6
        private const val UNDEFINED = 7
        private const val SSHORT = 8
        private const val SLONG = 9
        private const val IFD = 13

        private const val NONE = 1
        private const val LZW = 5
        private const val DEFLATE = 8
        private const val DEFLATE_OLD = 32946
        private const val PACKBITS = 32773

        private const val WHITE_IS_ZERO = 0
        private const val BLACK_IS_ZERO = 1
        private const val RGB = 2
        private const val PALETTE = 3

        /** More values than any tag of a photo has (an ICC profile is the largest): a damaged entry. */
        private const val MAX_VALUES = 64L shl 20

        fun isTiff(mimeType: String?, displayName: String?): Boolean =
            mimeType == "image/tiff" || mimeType == "image/tif" ||
                displayName?.substringAfterLast('.', "")?.lowercase().let { it == "tif" || it == "tiff" }

        /** Smaller strips are quick enough to decompress again. */
        private const val UNPACK_BYTES = 4L shl 20

        /**
         * Reads the header of the TIFF in [channel]; the channel stays open and must outlive the
         * reader. [scratch] is a folder for a temporary file, which some TIFFs need to be read
         * quickly a part at a time; [close] the reader to free it.
         */
        fun open(channel: FileChannel, scratch: File? = null): TiffReader = TiffReader(channel, scratch)

        internal fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

        internal fun to8(v: Int, bits: Int) = if (bits == 8) v else (v * 255 + 32767) / 65535

        /** TIFF LZW (MSB first, codes growing one code early) of [data], at most [expected] bytes. */
        internal fun lzw(data: ByteArray, expected: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream(min(expected, Int.MAX_VALUE.toLong()).toInt())
            val prefix = IntArray(4096)
            val suffix = ByteArray(4096)
            val first = ByteArray(4096)
            val length = IntArray(4096)
            for (i in 0 until 256) {
                suffix[i] = i.toByte()
                first[i] = i.toByte()
                length[i] = 1
            }
            val string = ByteArray(4096)
            var next = 258
            var width = 9
            var old = -1
            var bitBuffer = 0L
            var bitCount = 0
            var position = 0
            fun emit(code: Int) {
                var c = code
                val n = length[c]
                for (k in n - 1 downTo 0) {
                    string[k] = suffix[c]
                    c = prefix[c]
                }
                out.write(string, 0, n)
            }
            while (out.size() < expected) {
                while (bitCount < width && position < data.size) {
                    bitBuffer = (bitBuffer shl 8) or (data[position++].toLong() and 0xFF)
                    bitCount += 8
                }
                if (bitCount < width) break
                bitCount -= width
                val code = ((bitBuffer shr bitCount) and ((1L shl width) - 1)).toInt()
                bitBuffer = bitBuffer and ((1L shl bitCount) - 1)
                if (code == 257) break
                if (code == 256) {
                    next = 258
                    width = 9
                    old = -1
                    continue
                }
                if (old < 0) {
                    if (code > 255) throw UnsupportedTiff("damaged LZW data")
                    emit(code)
                    old = code
                    continue
                }
                val known = code < next
                if (!known && code != next) throw UnsupportedTiff("damaged LZW data")
                if (next < 4096) {
                    prefix[next] = old
                    suffix[next] = if (known) first[code] else first[old]
                    first[next] = first[old]
                    length[next] = length[old] + 1
                    next++
                }
                emit(code)
                old = code
                if (next >= (1 shl width) - 1 && width < 12) width++
            }
            return out.toByteArray()
        }

        /** PackBits runs of [data], at most [expected] bytes. */
        internal fun packBits(data: ByteArray, expected: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream(min(expected, Int.MAX_VALUE.toLong()).toInt())
            var i = 0
            while (i < data.size && out.size() < expected) {
                val n = data[i++].toInt()
                when {
                    n >= 0 -> {
                        val count = min(n + 1, data.size - i)
                        out.write(data, i, count)
                        i += count
                    }
                    n != -128 && i < data.size -> {
                        val v = data[i++].toInt()
                        repeat(1 - n) { out.write(v) }
                    }
                }
            }
            return out.toByteArray()
        }
    }
}

/**
 * Converts RGB samples described by a matrix/TRC ICC profile to Display P3 through tables:
 * samples to linear light, a 3x3 matrix, linear light to the sRGB curve P3 shares.
 */
internal class IccConverter private constructor(
    private val toLinear: Array<FloatArray>,
    private val matrix: FloatArray,
) {
    fun convert(r: Int, g: Int, b: Int): Int {
        val lr = toLinear[0][r]
        val lg = toLinear[1][g]
        val lb = toLinear[2][b]
        return TiffReader.argb(
            encode(matrix[0] * lr + matrix[1] * lg + matrix[2] * lb),
            encode(matrix[3] * lr + matrix[4] * lg + matrix[5] * lb),
            encode(matrix[6] * lr + matrix[7] * lg + matrix[8] * lb),
        )
    }

    private fun encode(v: Float): Int = ENCODE[(v.coerceIn(0f, 1f) * (ENCODE.size - 1) + 0.5f).toInt()]

    companion object {
        /** Linear light (0..1 in 4096 steps) to 8-bit values on the sRGB curve. */
        private val ENCODE = IntArray(4096) { (ColorProfile.SRGB.encode(it / 4095.0) * 255 + 0.5).toInt() }

        /** D50, the white an ICC profile's colorants are adapted to. */
        private val D50 = doubleArrayOf(0.9642, 1.0, 0.8249)
        private val D65 = doubleArrayOf(0.3127 / 0.3290, 1.0, (1 - 0.3127 - 0.3290) / 0.3290)
        private val BRADFORD = doubleArrayOf(0.8951, 0.2664, -0.1614, -0.7502, 1.7135, 0.0367, 0.0389, -0.0685, 1.0296)

        /**
         * A converter for the RGB matrix/TRC profile [icc], for samples of [bits] bits; null when
         * the profile is sRGB (nothing to convert) or not one this can read, which is then taken
         * as sRGB, as for a file with no profile.
         */
        fun from(icc: ByteArray, bits: Int): IccConverter? {
            val profile = runCatching { IccProfile.parse(icc) }.getOrNull() ?: return null
            if (profile.isSrgb()) return null
            // Colorants are adapted to D50: back to D65 with Bradford, then into P3.
            val bradfordInverse = Mat3.inverse(BRADFORD)
            val src = Mat3.apply(BRADFORD, D50)
            val dst = Mat3.apply(BRADFORD, D65)
            val scale = doubleArrayOf(dst[0] / src[0], 0.0, 0.0, 0.0, dst[1] / src[1], 0.0, 0.0, 0.0, dst[2] / src[2])
            val adapt = Mat3.multiply(bradfordInverse, Mat3.multiply(scale, BRADFORD))
            val toP3 = Mat3.multiply(Mat3.inverse(ColorProfile.DISPLAY_P3.toXyz), Mat3.multiply(adapt, profile.toXyzD50))
            val levels = 1 shl bits
            val tables = Array(3) { c ->
                FloatArray(levels) { v -> profile.curves[c].linear(v / (levels - 1.0)).toFloat() }
            }
            return IccConverter(tables, FloatArray(9) { toP3[it].toFloat() })
        }
    }
}

/** The colorants and tone curves of a matrix/TRC RGB ICC profile. */
internal class IccProfile(val toXyzD50: DoubleArray, val curves: List<Curve>) {
    /** A tone curve: encoded value (0..1) to linear light. */
    fun interface Curve {
        fun linear(v: Double): Double
    }

    /** Whether this describes sRGB closely enough that converting would change nothing visible. */
    fun isSrgb(): Boolean {
        val srgb = parseSrgbColorants()
        if ((0 until 9).any { kotlin.math.abs(toXyzD50[it] - srgb[it]) > 0.003 }) return false
        return curves.all { curve ->
            (1..9).all { k -> kotlin.math.abs(curve.linear(k / 10.0) - ColorProfile.SRGB.decode(k / 10.0)) < 0.004 }
        }
    }

    companion object {
        /** sRGB's colorants adapted to D50, as in the ICC's own sRGB profiles. */
        private fun parseSrgbColorants() = doubleArrayOf(
            0.4361, 0.3851, 0.1431,
            0.2225, 0.7169, 0.0606,
            0.0139, 0.0971, 0.7141,
        )

        fun parse(icc: ByteArray): IccProfile? {
            fun u32(o: Int): Long = ((icc[o].toLong() and 0xFF) shl 24) or ((icc[o + 1].toLong() and 0xFF) shl 16) or
                ((icc[o + 2].toLong() and 0xFF) shl 8) or (icc[o + 3].toLong() and 0xFF)
            fun u16(o: Int): Int = ((icc[o].toInt() and 0xFF) shl 8) or (icc[o + 1].toInt() and 0xFF)
            fun s15(o: Int): Double = u32(o).toInt() / 65536.0
            fun sig(o: Int) = String(icc, o, 4, Charsets.ISO_8859_1)
            if (icc.size < 132 || sig(36) != "acsp" || sig(16) != "RGB ") return null
            val count = u32(128).toInt()
            if (count !in 1..200 || 132 + count * 12 > icc.size) return null
            val tags = HashMap<String, IntRange>()
            for (i in 0 until count) {
                val p = 132 + i * 12
                val offset = u32(p + 4).toInt()
                val size = u32(p + 8).toInt()
                if (offset >= 0 && size >= 8 && offset + size <= icc.size) tags[sig(p)] = offset until offset + size
            }
            fun xyz(name: String): DoubleArray? {
                val at = tags[name]?.first ?: return null
                if (sig(at) != "XYZ " || tags.getValue(name).last < at + 19) return null
                return doubleArrayOf(s15(at + 8), s15(at + 12), s15(at + 16))
            }
            fun curve(name: String): Curve? {
                val range = tags[name] ?: return null
                val at = range.first
                return when (sig(at)) {
                    "curv" -> {
                        val n = u32(at + 8).toInt()
                        when {
                            n == 0 -> Curve { it }
                            n == 1 -> u16(at + 12).div(256.0).let { g -> Curve { v -> v.pow(g) } }
                            at + 12 + n * 2 <= range.last + 1 -> {
                                val table = DoubleArray(n) { u16(at + 12 + it * 2) / 65535.0 }
                                Curve { v ->
                                    val x = v.coerceIn(0.0, 1.0) * (n - 1)
                                    val i = x.toInt().coerceAtMost(n - 2)
                                    table[i] + (table[i + 1] - table[i]) * (x - i)
                                }
                            }
                            else -> null
                        }
                    }
                    "para" -> {
                        val type = u16(at + 8)
                        val params = listOf(1, 3, 4, 5, 7).getOrNull(type) ?: return null
                        if (at + 12 + params * 4 > range.last + 1) return null
                        val p = DoubleArray(7) { if (it < params) s15(at + 12 + it * 4) else 0.0 }
                        val (g, a, b) = Triple(p[0], p[1], p[2])
                        when (type) {
                            0 -> Curve { v -> v.coerceAtLeast(0.0).pow(g) }
                            1 -> Curve { v -> if (v >= -b / a) (a * v + b).pow(g) else 0.0 }
                            2 -> Curve { v -> if (v >= -b / a) (a * v + b).pow(g) + p[3] else p[3] }
                            3 -> Curve { v -> if (v >= p[4]) (a * v + b).pow(g) else p[3] * v }
                            else -> Curve { v -> if (v >= p[4]) (a * v + b).pow(g) + p[5] else p[3] * v + p[6] }
                        }
                    }
                    else -> null
                }
            }
            val r = xyz("rXYZ") ?: return null
            val g = xyz("gXYZ") ?: return null
            val b = xyz("bXYZ") ?: return null
            val curves = listOf(curve("rTRC") ?: return null, curve("gTRC") ?: return null, curve("bTRC") ?: return null)
            val matrix = doubleArrayOf(r[0], g[0], b[0], r[1], g[1], b[1], r[2], g[2], b[2])
            return IccProfile(matrix, curves)
        }
    }
}
