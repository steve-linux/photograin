// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Luminance unsharp mask for output sharpening. The detail (brightness minus its Gaussian blur)
 * is added equally to red, green and blue, so edges get crisper without colored halos.
 */
object UnsharpMask {
    /** Rows of context a band needs above and below for a blur of [sigma]. */
    fun margin(sigma: Float): Int = ceil(3 * sigma).toInt() + 1

    /**
     * Sharpens rows [first] until [last] (exclusive) of [px], a band of [width] x [rows] RGBA
     * pixels (4 values each, alpha untouched) whose values run 0..[maxValue]. Rows outside the
     * range only feed the blur. Colors are kept within 0..alpha, as premultiplied pixels need.
     * Differences below [threshold] (a fraction of [maxValue]) are left alone, so smooth skies and
     * noise are not sharpened.
     */
    fun apply(
        px: FloatArray,
        width: Int,
        rows: Int,
        sigma: Float,
        amount: Float,
        maxValue: Float,
        first: Int = 0,
        last: Int = rows,
        threshold: Float = 0.006f,
    ) {
        require(px.size >= width * rows * 4)
        if (sigma <= 0f || amount <= 0f || width <= 0 || rows <= 0) return
        val kernel = kernel(sigma)
        val r = kernel.size / 2
        val n = width * rows
        val luma = FloatArray(n)
        for (i in 0 until n) luma[i] = 0.2126f * px[i * 4] + 0.7152f * px[i * 4 + 1] + 0.0722f * px[i * 4 + 2]
        // Horizontal pass, edges repeated.
        val tmp = FloatArray(n)
        for (y in 0 until rows) {
            val row = y * width
            for (x in 0 until width) {
                var s = 0f
                for (k in -r..r) s += kernel[k + r] * luma[row + (x + k).coerceIn(0, width - 1)]
                tmp[row + x] = s
            }
        }
        val t = threshold * maxValue
        val from = first.coerceIn(0, rows)
        val to = last.coerceIn(from, rows)
        for (y in from until to) {
            for (x in 0 until width) {
                var blur = 0f
                for (k in -r..r) blur += kernel[k + r] * tmp[(y + k).coerceIn(0, rows - 1) * width + x]
                val i = y * width + x
                val d = luma[i] - blur
                // Soft threshold: detail under it fades in instead of switching on.
                val a = abs(d)
                val weight = if (a >= 2 * t) 1f else if (a <= t) 0f else (a - t) / t
                val add = d * amount * weight
                if (add == 0f) continue
                val o = i * 4
                val alpha = px[o + 3]
                // Fully transparent pixels stay empty.
                if (alpha <= 0f) continue
                val top = min(alpha, maxValue)
                for (c in 0 until 3) px[o + c] = max(0f, min(top, px[o + c] + add))
            }
        }
    }

    /** Normalized Gaussian weights out to three sigmas. */
    internal fun kernel(sigma: Float): FloatArray {
        val r = max(1, ceil(3 * sigma).toInt())
        val k = FloatArray(2 * r + 1) { i ->
            val x = (i - r).toFloat()
            exp(-(x * x) / (2 * sigma * sigma))
        }
        val sum = k.sum()
        for (i in k.indices) k[i] /= sum
        return k
    }
}
