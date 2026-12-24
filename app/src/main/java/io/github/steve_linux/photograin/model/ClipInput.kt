// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * What the CLIP image model of the search pack sees: the middle square of a photo, [SIZE] pixels
 * a side, shrunk the way CLIP's own preparation shrinks it (Pillow's bicubic with its filter
 * widened to the scale, which averages away detail instead of skipping it). A plain bilinear
 * shrink moves the features enough to change what a photo is found by.
 */
object ClipInput {
    const val SIZE = 224

    /** CLIP's normalization of each channel of v / 255: (v - mean) / deviation. */
    val MEAN = floatArrayOf(0.48145466f, 0.4578275f, 0.40821073f)
    val DEVIATION = floatArrayOf(0.26862954f, 0.26130258f, 0.27577711f)

    /** The middle square of the ARGB [pixels], [width] x [height], resized to [size] a side. */
    fun square(pixels: IntArray, width: Int, height: Int, size: Int = SIZE): IntArray {
        require(pixels.size == width * height && width > 0 && height > 0)
        val side = minOf(width, height)
        val left = (width - side) / 2
        val top = (height - side) / 2
        val crop = IntArray(side * side)
        for (y in 0 until side) System.arraycopy(pixels, (top + y) * width + left, crop, y * side, side)
        return resize(crop, side, side, size, size)
    }

    /**
     * [pixels] ([width] x [height], ARGB) resized to [outWidth] x [outHeight] as Pillow's
     * Image.resize with BICUBIC does: across, then down, rounding to 8 bits after each pass.
     */
    fun resize(pixels: IntArray, width: Int, height: Int, outWidth: Int, outHeight: Int): IntArray {
        val across = if (outWidth == width) pixels else pass(pixels, width, height, outWidth, horizontal = true)
        return if (outHeight == height) across.copyOf() else pass(across, outWidth, height, outHeight, horizontal = false)
    }

    private class Weights(val start: IntArray, val count: IntArray, val values: Array<FloatArray>)

    private fun weights(inSize: Int, outSize: Int): Weights {
        val scale = inSize.toDouble() / outSize
        val filterScale = max(scale, 1.0)
        val support = 2.0 * filterScale
        val start = IntArray(outSize)
        val count = IntArray(outSize)
        val values = Array(outSize) { FloatArray(ceil(support).toInt() * 2 + 1) }
        for (o in 0 until outSize) {
            val center = (o + 0.5) * scale
            val first = maxOf((center - support + 0.5).toInt(), 0)
            val last = minOf((center + support + 0.5).toInt(), inSize)
            var total = 0.0
            val k = DoubleArray(last - first)
            for (x in k.indices) {
                k[x] = bicubic((x + first - center + 0.5) / filterScale)
                total += k[x]
            }
            start[o] = first
            count[o] = k.size
            for (x in k.indices) values[o][x] = if (total != 0.0) (k[x] / total).toFloat() else 0f
        }
        return Weights(start, count, values)
    }

    private fun bicubic(t: Double): Double {
        val a = -0.5
        val x = if (t < 0) -t else t
        return when {
            x < 1.0 -> ((a + 2.0) * x - (a + 3.0)) * x * x + 1.0
            x < 2.0 -> (((x - 5.0) * x + 8.0) * x - 4.0) * a
            else -> 0.0
        }
    }

    private fun pass(pixels: IntArray, width: Int, height: Int, outSize: Int, horizontal: Boolean): IntArray {
        val w = weights(if (horizontal) width else height, outSize)
        val outW = if (horizontal) outSize else width
        val outH = if (horizontal) height else outSize
        val out = IntArray(outW * outH)
        for (y in 0 until outH) for (x in 0 until outW) {
            val o = if (horizontal) x else y
            var r = 0f
            var g = 0f
            var b = 0f
            val values = w.values[o]
            for (k in 0 until w.count[o]) {
                val src = w.start[o] + k
                val p = if (horizontal) pixels[y * width + src] else pixels[src * width + x]
                val weight = values[k]
                r += (p shr 16 and 255) * weight
                g += (p shr 8 and 255) * weight
                b += (p and 255) * weight
            }
            out[y * outW + x] = (0xFF shl 24) or (clamp(r) shl 16) or (clamp(g) shl 8) or clamp(b)
        }
        return out
    }

    private fun clamp(v: Float): Int = v.roundToInt().coerceIn(0, 255)
}
