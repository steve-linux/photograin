// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * A DNG camera profile (.dcp), the format Adobe Camera Raw, Lightroom and darktable use for a
 * camera's color rendering. Read from the public DNG specification (chapter 6, "Mapping Camera
 * Color Space to CIE XYZ Space", and the profile tags of 1.4): a TIFF-like file with "RC" in
 * place of 42, holding a hue/saturation/value map and a look table (both in linear ProPhoto
 * RGB) and a tone curve.
 *
 * Its color and forward matrices ([camera]) replace the standard matrix LibRaw develops the
 * camera's colors with, blended between the two calibration lights by each photo's white
 * balance (see [DcpCamera] and RawColor.correction). What a profile adds on top, its hue
 * twists, saturation, look and tone, is baked into a 3D table like the other imported
 * profiles, see [toCube].
 */
class DcpProfile(
    val name: String?,
    val cameraModel: String?,
    val hueSatMap: HsvMap?,
    val lookTable: HsvMap?,
    /** (x, y) pairs from 0 to 1, or null. */
    val toneCurve: FloatArray?,
    /** The sensor's color matrices, or null when the profile has none. */
    val camera: DcpCamera? = null,
) {
    /**
     * A table of hue shifts (degrees), saturation and value scales over [hues] x [sats] x [vals]
     * divisions, with value slowest, then hue, then saturation, three floats per entry.
     * [srgbValues] indexes value by its sRGB encoding instead of linearly.
     */
    class HsvMap(val hues: Int, val sats: Int, val vals: Int, val data: FloatArray, val srgbValues: Boolean) {
        init {
            require(hues >= 1 && sats >= 2 && vals >= 1) { "Bad map dimensions" }
            require(data.size == hues * sats * vals * 3) { "Map has the wrong number of entries" }
        }

        /** Moves the linear ProPhoto color [rgb] in place. */
        fun apply(rgb: FloatArray) {
            val hsv = toHsv(rgb)
            var h = hsv[0]
            var s = hsv[1]
            var v = hsv[2]
            val hScaled = if (hues < 2) 0f else h * hues / 6f
            val sScaled = s * (sats - 1)
            val vIndexValue = if (srgbValues) srgbEncode(v) else v
            val vScaled = if (vals < 2) 0f else vIndexValue.coerceIn(0f, 1f) * (vals - 1)

            var h0 = floor(hScaled).toInt()
            var h1 = h0 + 1
            if (h0 >= hues - 1) {
                h0 = hues - 1
                h1 = 0
            }
            val hf = (hScaled - floor(hScaled)).coerceIn(0f, 1f)
            val s0 = min(floor(sScaled).toInt(), sats - 2)
            val sf = (sScaled - s0).coerceIn(0f, 1f)
            val v0 = if (vals < 2) 0 else min(floor(vScaled).toInt(), vals - 2)
            val vf = if (vals < 2) 0f else (vScaled - v0).coerceIn(0f, 1f)

            val out = FloatArray(3)
            for (c in 0..2) {
                fun at(vi: Int, hi: Int, si: Int) = data[((vi * hues + (if (hues < 2) 0 else hi)) * sats + si) * 3 + c]
                fun plane(vi: Int): Float {
                    val a = at(vi, h0, s0) * (1 - sf) + at(vi, h0, s0 + 1) * sf
                    val b = at(vi, h1, s0) * (1 - sf) + at(vi, h1, s0 + 1) * sf
                    return a * (1 - hf) + b * hf
                }
                out[c] = if (vals < 2) plane(0) else plane(v0) * (1 - vf) + plane(v0 + 1) * vf
            }
            h += out[0] * 6f / 360f
            while (h < 0f) h += 6f
            while (h >= 6f) h -= 6f
            s = (s * out[1]).coerceIn(0f, 1f)
            v = if (srgbValues) srgbDecode((srgbEncode(v) * out[2]).coerceIn(0f, 1f)) else (v * out[2]).coerceIn(0f, 1f)
            fromHsv(h, s, v, rgb)
        }
    }

    /** True when there is nothing to bake: the profile would leave every color as it is. */
    val isEmpty: Boolean get() = hueSatMap == null && lookTable == null && toneCurve == null && camera == null

    /**
     * The profile as .cube text: a [size]³ table from sRGB-encoded colors to their rendering,
     * the input Photograin's imported profiles take.
     */
    fun toCube(size: Int = 33): String {
        val curve = toneCurve?.let { ToneCurve(it) }
        val sb = StringBuilder()
        val title = listOfNotNull(cameraModel, name).joinToString(" · ").ifBlank { "DCP" }
        sb.append("TITLE \"").append(title.replace('"', '\'')).append("\"\n")
        sb.append("LUT_3D_SIZE ").append(size).append('\n')
        val n = (size - 1).toFloat()
        val rgb = FloatArray(3)
        val lin = FloatArray(3)
        for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
            lin[0] = srgbDecode(r / n)
            lin[1] = srgbDecode(g / n)
            lin[2] = srgbDecode(b / n)
            mul(SRGB_TO_PROPHOTO, lin, rgb)
            for (c in 0..2) rgb[c] = rgb[c].coerceIn(0f, 1f)
            hueSatMap?.apply(rgb)
            lookTable?.apply(rgb)
            curve?.applyRgb(rgb)
            mul(PROPHOTO_TO_SRGB, rgb, lin)
            sb.append(String.format(Locale.ROOT, "%.6f %.6f %.6f\n",
                srgbEncode(lin[0].coerceIn(0f, 1f)), srgbEncode(lin[1].coerceIn(0f, 1f)), srgbEncode(lin[2].coerceIn(0f, 1f))))
        }
        return sb.toString()
    }

    /** A monotone cubic through the curve's points (Fritsch-Carlson), applied keeping hue as DNG does. */
    private class ToneCurve(points: FloatArray) {
        private val x: FloatArray
        private val y: FloatArray
        private val m: FloatArray

        init {
            val n = points.size / 2
            val pairs = (0 until n).map { points[2 * it] to points[2 * it + 1] }.sortedBy { it.first }
            x = FloatArray(n) { pairs[it].first }
            y = FloatArray(n) { pairs[it].second }
            val d = FloatArray(max(0, n - 1)) { (y[it + 1] - y[it]) / max(1e-6f, x[it + 1] - x[it]) }
            m = FloatArray(n) { i ->
                when (i) {
                    0 -> d.firstOrNull() ?: 1f
                    n - 1 -> d.last()
                    else -> if (d[i - 1] * d[i] <= 0f) 0f else (d[i - 1] + d[i]) / 2
                }
            }
            for (i in d.indices) {
                if (d[i] == 0f) {
                    m[i] = 0f
                    m[i + 1] = 0f
                } else {
                    val a = m[i] / d[i]
                    val b = m[i + 1] / d[i]
                    val h = a * a + b * b
                    if (h > 9f) {
                        val t = 3f / kotlin.math.sqrt(h)
                        m[i] = t * a * d[i]
                        m[i + 1] = t * b * d[i]
                    }
                }
            }
        }

        fun at(v: Float): Float {
            if (v <= x.first()) return y.first()
            if (v >= x.last()) return y.last()
            val i = x.indexOfLast { it <= v }.coerceIn(0, x.size - 2)
            val h = x[i + 1] - x[i]
            if (h <= 0f) return y[i]
            val t = (v - x[i]) / h
            val t2 = t * t
            val t3 = t2 * t
            return (2 * t3 - 3 * t2 + 1) * y[i] + (t3 - 2 * t2 + t) * h * m[i] +
                (-2 * t3 + 3 * t2) * y[i + 1] + (t3 - t2) * h * m[i + 1]
        }

        /**
         * The curve on the largest and smallest channel, the middle one placed between them as
         * before, so the curve changes contrast without turning hues.
         */
        fun applyRgb(rgb: FloatArray) {
            val order = intArrayOf(0, 1, 2).sortedByDescending { rgb[it] }
            val hi = rgb[order[0]]
            val mid = rgb[order[1]]
            val lo = rgb[order[2]]
            val hi2 = at(hi)
            val lo2 = at(lo)
            val mid2 = if (hi > lo) lo2 + (hi2 - lo2) * (mid - lo) / (hi - lo) else hi2
            rgb[order[0]] = hi2
            rgb[order[1]] = mid2
            rgb[order[2]] = lo2
        }
    }

    companion object {
        private const val TAG_UNIQUE_CAMERA_MODEL = 50708
        private const val TAG_COLOR_MATRIX_1 = 50721
        private const val TAG_COLOR_MATRIX_2 = 50722
        private const val TAG_FORWARD_MATRIX_1 = 50964
        private const val TAG_FORWARD_MATRIX_2 = 50965
        private const val TAG_ILLUMINANT_1 = 50778
        private const val TAG_ILLUMINANT_2 = 50779
        private const val TAG_PROFILE_NAME = 50936
        private const val TAG_HUE_SAT_DIMS = 50937
        private const val TAG_HUE_SAT_DATA_1 = 50938
        private const val TAG_HUE_SAT_DATA_2 = 50939
        private const val TAG_TONE_CURVE = 50940
        private const val TAG_LOOK_DIMS = 50981
        private const val TAG_LOOK_DATA = 50982
        private const val TAG_HUE_SAT_ENCODING = 51107
        private const val TAG_LOOK_ENCODING = 51108

        /** EXIF light sources that are daylight or close to it, as opposed to tungsten (17, A). */
        private val DAYLIGHT = setOf(1, 4, 9, 10, 11, 18, 19, 20, 21, 22, 23)

        /** Whether [bytes] look like a DCP file: "IIRC" or "MMCR". */
        fun isDcp(bytes: ByteArray): Boolean = bytes.size >= 8 &&
            ((bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'R'.code.toByte() && bytes[3] == 'C'.code.toByte()) ||
                (bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() && bytes[2] == 'C'.code.toByte() && bytes[3] == 'R'.code.toByte()))

        /** Reads a DCP file; throws [IllegalArgumentException] with a reason when it is not one. */
        fun parse(bytes: ByteArray): DcpProfile {
            require(isDcp(bytes)) { "Not a DNG camera profile" }
            val buf = ByteBuffer.wrap(bytes).order(if (bytes[0] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            val ifd = buf.getInt(4).toLong() and 0xFFFFFFFFL
            require(ifd >= 8 && ifd < bytes.size - 2) { "Damaged profile" }
            val count = buf.getShort(ifd.toInt()).toInt() and 0xFFFF
            require(ifd + 2 + count * 12L <= bytes.size) { "Damaged profile" }

            val entries = HashMap<Int, Entry>()
            for (i in 0 until count) {
                val at = ifd.toInt() + 2 + i * 12
                val tag = buf.getShort(at).toInt() and 0xFFFF
                val type = buf.getShort(at + 2).toInt() and 0xFFFF
                val n = buf.getInt(at + 4).toLong() and 0xFFFFFFFFL
                val size = n * typeSize(type)
                require(size <= bytes.size) { "Damaged profile" }
                val offset = if (size <= 4) at + 8L else buf.getInt(at + 8).toLong() and 0xFFFFFFFFL
                require(offset + size <= bytes.size) { "Damaged profile" }
                entries[tag] = Entry(type, n.toInt(), offset.toInt())
            }

            fun text(tag: Int): String? = entries[tag]?.let { e ->
                String(bytes, e.offset, e.count, Charsets.ISO_8859_1).trimEnd('\u0000').trim().takeIf { it.isNotEmpty() }
            }
            fun ints(tag: Int): IntArray? = entries[tag]?.let { e ->
                IntArray(e.count) { k ->
                    when (e.type) {
                        3 -> buf.getShort(e.offset + 2 * k).toInt() and 0xFFFF
                        4, 9 -> buf.getInt(e.offset + 4 * k)
                        else -> 0
                    }
                }
            }
            fun floats(tag: Int): FloatArray? = entries[tag]?.takeIf { it.type == 11 }?.let { e ->
                FloatArray(e.count) { k -> buf.getFloat(e.offset + 4 * k) }
            }
            fun matrix(tag: Int): DoubleArray? = entries[tag]?.takeIf { (it.type == 10 || it.type == 5) && it.count == 9 }?.let { e ->
                DoubleArray(9) { k ->
                    val num = buf.getInt(e.offset + 8 * k)
                    val den = buf.getInt(e.offset + 8 * k + 4)
                    if (e.type == 5) {
                        val n = num.toLong() and 0xFFFFFFFFL
                        val dd = den.toLong() and 0xFFFFFFFFL
                        if (dd == 0L) Double.NaN else n.toDouble() / dd
                    } else if (den == 0) Double.NaN else num.toDouble() / den
                }
            }?.takeIf { m -> m.all { it.isFinite() } }
            fun map(dimsTag: Int, data: FloatArray?, encodingTag: Int): HsvMap? {
                val dims = ints(dimsTag) ?: return null
                if (data == null || dims.size < 3) return null
                return HsvMap(dims[0], dims[1], max(1, dims[2]), data, srgbValues = ints(encodingTag)?.firstOrNull() == 1)
            }

            // Two maps are measured under two lights: the daylight one suits most photos.
            val data1 = floats(TAG_HUE_SAT_DATA_1)
            val data2 = floats(TAG_HUE_SAT_DATA_2)
            val light1 = ints(TAG_ILLUMINANT_1)?.firstOrNull() ?: 0
            val light2 = ints(TAG_ILLUMINANT_2)?.firstOrNull() ?: 0
            val hueSatData = when {
                data2 != null && light2 in DAYLIGHT && light1 !in DAYLIGHT -> data2
                else -> data1 ?: data2
            }
            return DcpProfile(
                name = text(TAG_PROFILE_NAME),
                cameraModel = text(TAG_UNIQUE_CAMERA_MODEL),
                hueSatMap = map(TAG_HUE_SAT_DIMS, hueSatData, TAG_HUE_SAT_ENCODING),
                lookTable = map(TAG_LOOK_DIMS, floats(TAG_LOOK_DATA), TAG_LOOK_ENCODING),
                toneCurve = floats(TAG_TONE_CURVE)?.takeIf { it.size >= 4 && it.size % 2 == 0 },
                camera = matrix(TAG_COLOR_MATRIX_1)?.let { cm1 ->
                    val cm2 = matrix(TAG_COLOR_MATRIX_2)
                    runCatching {
                        DcpCamera(
                            cameraModel = text(TAG_UNIQUE_CAMERA_MODEL),
                            colorMatrix1 = cm1,
                            colorMatrix2 = cm2,
                            forwardMatrix1 = matrix(TAG_FORWARD_MATRIX_1),
                            forwardMatrix2 = matrix(TAG_FORWARD_MATRIX_2).takeIf { cm2 != null },
                            illuminant1 = light1,
                            illuminant2 = if (cm2 != null) light2 else 0,
                        )
                    }.getOrNull()
                },
            )
        }

        private class Entry(val type: Int, val count: Int, val offset: Int)

        private fun typeSize(type: Int): Long = when (type) {
            1, 2, 6, 7 -> 1
            3, 8 -> 2
            4, 9, 11 -> 4
            5, 10, 12 -> 8
            else -> 1
        }

        /** Linear sRGB (D65) to linear ProPhoto RGB (D50), through XYZ with Bradford adaptation. */
        internal val SRGB_TO_PROPHOTO = floatArrayOf(
            0.5293f, 0.3301f, 0.1406f,
            0.0984f, 0.8735f, 0.0282f,
            0.0169f, 0.1177f, 0.8654f,
        )
        internal val PROPHOTO_TO_SRGB = invert(SRGB_TO_PROPHOTO)

        private fun mul(m: FloatArray, v: FloatArray, out: FloatArray) {
            for (r in 0..2) out[r] = m[3 * r] * v[0] + m[3 * r + 1] * v[1] + m[3 * r + 2] * v[2]
        }

        private fun invert(m: FloatArray): FloatArray {
            val a = m.map { it.toDouble() }
            val det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
            val inv = doubleArrayOf(
                a[4] * a[8] - a[5] * a[7], a[2] * a[7] - a[1] * a[8], a[1] * a[5] - a[2] * a[4],
                a[5] * a[6] - a[3] * a[8], a[0] * a[8] - a[2] * a[6], a[2] * a[3] - a[0] * a[5],
                a[3] * a[7] - a[4] * a[6], a[1] * a[6] - a[0] * a[7], a[0] * a[4] - a[1] * a[3],
            )
            return FloatArray(9) { (inv[it] / det).toFloat() }
        }

        internal fun toHsv(rgb: FloatArray): FloatArray {
            val r = rgb[0]
            val g = rgb[1]
            val b = rgb[2]
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            val gap = hi - lo
            var h = 0f
            if (gap > 0f) {
                h = when (hi) {
                    r -> ((g - b) / gap).let { if (it < 0f) it + 6f else it }
                    g -> 2f + (b - r) / gap
                    else -> 4f + (r - g) / gap
                }
            }
            return floatArrayOf(h, if (hi > 0f) gap / hi else 0f, hi)
        }

        internal fun fromHsv(h: Float, s: Float, v: Float, out: FloatArray) {
            if (s <= 0f) {
                out[0] = v; out[1] = v; out[2] = v
                return
            }
            val hh = if (h >= 6f) h - 6f else h
            val i = floor(hh).toInt()
            val f = hh - i
            val p = v * (1 - s)
            val q = v * (1 - s * f)
            val t = v * (1 - s * (1 - f))
            when (i) {
                0 -> { out[0] = v; out[1] = t; out[2] = p }
                1 -> { out[0] = q; out[1] = v; out[2] = p }
                2 -> { out[0] = p; out[1] = v; out[2] = t }
                3 -> { out[0] = p; out[1] = q; out[2] = v }
                4 -> { out[0] = t; out[1] = p; out[2] = v }
                else -> { out[0] = v; out[1] = p; out[2] = q }
            }
        }

        private fun srgbDecode(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
        private fun srgbEncode(c: Float): Float = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f
    }
}
