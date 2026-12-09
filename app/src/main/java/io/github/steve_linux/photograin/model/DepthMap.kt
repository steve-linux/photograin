// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The part of the scene a [MaskType.DEPTH] mask selects, by distance from the camera. Depths
 * are relative to the photo: 0 is the farthest thing in it, 1 the nearest (see [DepthMap]).
 * The mask is full from [low] to [high] and fades to nothing over [feather] on either side.
 */
@Serializable
data class DepthRange(
    val low: Float = 0.6f,
    val high: Float = 1f,
    val feather: Float = 0.2f,
) {
    /** Strength 0..1 of the mask at depth [d] (0..1). */
    fun weight(d: Float): Float {
        val f = max(feather, 0.002f)
        val lo = min(low, high)
        val hi = max(low, high)
        // The ends of the scale need no fade: nothing lies beyond them.
        val rise = if (lo <= 0f) 1f else smooth(lo - f, lo, d)
        val fall = if (hi >= 1f) 1f else 1f - smooth(hi, hi + f, d)
        return rise * fall
    }

    /** The same width of range moved so it is centered on [depth], within 0..1. */
    fun focusedOn(depth: Float): DepthRange {
        val width = (max(low, high) - min(low, high)).coerceIn(0f, 1f)
        val lo = (depth - width / 2f).coerceIn(0f, 1f - width)
        return copy(low = lo, high = lo + width)
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    companion object {
        /** The in-focus band a depth blur starts with: narrow, around what it focuses on. */
        const val FOCUS_WIDTH = 0.1f

        /** How gradually a depth blur grows with the distance from the focus. */
        const val BLUR_FEATHER = 0.35f
    }
}

/**
 * How far each part of a photo is from the camera, estimated by the depth model (see
 * docs/MODELS.md): 0 for the farthest to 255 for the nearest, over the [BrushRaster] grid of
 * the source as stored, like a [SubjectMask]. The model gives relative inverse depth, so the
 * values say what is nearer, not by how many meters; the blur of a real lens grows in the same
 * measure, with the difference of inverse depth from the focus.
 */
class DepthMap(val map: SubjectMask) {
    val width get() = map.width
    val height get() = map.height

    private val bands = LinkedHashMap<DepthRange, SubjectMask>()

    /** Depth 0..1 at source-normalized ([x], [y]), from the nearest cell. */
    fun depthAt(x: Float, y: Float): Float {
        val i = floor(x * width).toInt().coerceIn(0, width - 1)
        val j = floor(y * height).toInt().coerceIn(0, height - 1)
        return (map.data[j * width + i].toInt() and 0xFF) / 255f
    }

    /**
     * The mask of the pixels within [range]. The same range gives the same object, so the
     * rasters built from it are not redrawn; the last few ranges are kept.
     */
    @Synchronized
    fun band(range: DepthRange): SubjectMask {
        bands[range]?.let { return it }
        val lut = ByteArray(256) { (range.weight(it / 255f) * 255f).roundToInt().coerceIn(0, 255).toByte() }
        val out = ByteArray(map.data.size) { lut[map.data[it].toInt() and 0xFF] }
        val mask = SubjectMask(width, height, out)
        if (bands.size >= KEPT) bands.remove(bands.keys.first())
        bands[range] = mask
        return mask
    }

    companion object {
        private const val KEPT = 4

        /** The model sees the photo squeezed to this square. */
        const val MODEL_SIZE = 518

        /** The share of the photo, at either end, ignored when stretching the depths to 0..1. */
        const val CLIP = 0.01f

        /** The radius of the edge-aware smoothing, in grid cells, and how much it smooths. */
        const val GUIDE_RADIUS = 6
        const val GUIDE_EPSILON = 1e-3f

        /**
         * The depth map for a source whose grid is [width] x [height], from the model's upright
         * output [raw] ([n] squared values, larger is nearer) for orientation [base]. With
         * [guide], the brightness 0..1 of each grid cell, the edges of the depths are snapped
         * to the edges of the photo, which the model sees at a lower resolution.
         */
        fun fromModel(
            raw: FloatArray, base: BaseOrientation, width: Int, height: Int, n: Int = MODEL_SIZE,
            guide: FloatArray? = null,
        ): DepthMap {
            require(raw.size == n * n) { "Expected ${n * n} model values, got ${raw.size}" }
            require(guide == null || guide.size == width * height) { "The guide must have the size of the grid" }
            val sorted = raw.copyOf().also { it.sort() }
            val lo = sorted[(CLIP * (sorted.size - 1)).toInt()]
            val hi = sorted[((1f - CLIP) * (sorted.size - 1)).toInt()]
            val span = max(hi - lo, 1e-6f)
            val upright = SubjectMask.uprightToStored(base, n)
            val stored = FloatArray(n * n)
            for (i in 0 until n * n) stored[upright[i]] = ((raw[i] - lo) / span).coerceIn(0f, 1f)
            var depth = FloatArray(width * height)
            for (y in 0 until height) for (x in 0 until width) {
                depth[y * width + x] = SubjectMask.bilinear(stored, n, n, (x + 0.5f) * n / width - 0.5f, (y + 0.5f) * n / height - 0.5f)
            }
            if (guide != null) depth = guidedFilter(guide, depth, width, height, GUIDE_RADIUS, GUIDE_EPSILON)
            return DepthMap(SubjectMask(width, height, ByteArray(width * height) { (depth[it] * 255f).roundToInt().coerceIn(0, 255).toByte() }))
        }

        /**
         * The guided filter of He, Sun and Tang (2010): [p] smoothed within boxes of [radius]
         * cells while following the edges of [guide]. Linear in the number of cells.
         */
        fun guidedFilter(guide: FloatArray, p: FloatArray, w: Int, h: Int, radius: Int, epsilon: Float): FloatArray {
            val meanI = boxMean(guide, w, h, radius)
            val meanP = boxMean(p, w, h, radius)
            val corrIP = boxMean(FloatArray(w * h) { guide[it] * p[it] }, w, h, radius)
            val corrII = boxMean(FloatArray(w * h) { guide[it] * guide[it] }, w, h, radius)
            val a = FloatArray(w * h)
            val b = FloatArray(w * h)
            for (i in 0 until w * h) {
                val variance = corrII[i] - meanI[i] * meanI[i]
                val covariance = corrIP[i] - meanI[i] * meanP[i]
                a[i] = covariance / (variance + epsilon)
                b[i] = meanP[i] - a[i] * meanI[i]
            }
            val meanA = boxMean(a, w, h, radius)
            val meanB = boxMean(b, w, h, radius)
            return FloatArray(w * h) { (meanA[it] * guide[it] + meanB[it]).coerceIn(0f, 1f) }
        }

        /** The mean of [v] over the box of [r] cells around each cell, clipped at the borders. */
        fun boxMean(v: FloatArray, w: Int, h: Int, r: Int): FloatArray {
            // Summed-area table, in doubles so large grids keep their precision.
            val sum = DoubleArray((w + 1) * (h + 1))
            for (y in 0 until h) {
                var row = 0.0
                for (x in 0 until w) {
                    row += v[y * w + x]
                    sum[(y + 1) * (w + 1) + x + 1] = sum[y * (w + 1) + x + 1] + row
                }
            }
            val out = FloatArray(w * h)
            for (y in 0 until h) {
                val y0 = max(0, y - r)
                val y1 = min(h, y + r + 1)
                for (x in 0 until w) {
                    val x0 = max(0, x - r)
                    val x1 = min(w, x + r + 1)
                    val s = sum[y1 * (w + 1) + x1] - sum[y0 * (w + 1) + x1] - sum[y1 * (w + 1) + x0] + sum[y0 * (w + 1) + x0]
                    out[y * w + x] = (s / ((y1 - y0) * (x1 - x0))).toFloat()
                }
            }
            return out
        }
    }
}
