// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.render

import java.nio.ByteBuffer
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where the colors of the photo fall on the color wheel, as a video vectorscope shows them: hue is the angle
 * around the center and saturation the distance from it. The axes are the BT.709 color differences of the
 * gamma-encoded pixels (Cb to the right, Cr up), so red sits up and left, yellow down and left, blue to the right,
 * and the skin tones of every complexion gather along one line, up and to the left.
 *
 * Each cell of the [SIZE]×[SIZE] grid keeps how many pixels landed in it and the sum of their colors, so the
 * scope can paint each spot in the colors that made it.
 */
class Vectorscope private constructor(
    /** Pixels per cell, row 0 at the top (most Cr). */
    val counts: IntArray,
    private val sumRed: IntArray,
    private val sumGreen: IntArray,
    private val sumBlue: IntArray,
    /** Opaque pixels counted. */
    val total: Int,
) {
    /**
     * The scope as ARGB pixels, [SIZE]×[SIZE] rows from the top. Each occupied cell takes the average color of its
     * pixels, brightened to full value so dark and light pixels of the same hue read the same, and an opacity that
     * grows with the logarithm of its count, so a few stray pixels still show next to large areas of one color.
     */
    fun toArgb(): IntArray {
        val peak = counts.max()
        val out = IntArray(SIZE * SIZE)
        if (peak == 0) return out
        val logPeak = ln(1.0 + peak)
        for (i in out.indices) {
            val n = counts[i]
            if (n == 0) continue
            val r = sumRed[i].toFloat() / n
            val g = sumGreen[i].toFloat() / n
            val b = sumBlue[i].toFloat() / n
            // Near-neutral cells would turn white anyway; the boost keeps saturated hues vivid.
            val top = max(max(r, g), max(b, 1f))
            val scale = 255f / top
            val alpha = (MIN_ALPHA + (1f - MIN_ALPHA) * (ln(1.0 + n) / logPeak).toFloat()) * 255f
            out[i] = (alpha.roundToInt().coerceIn(0, 255) shl 24) or
                ((r * scale).roundToInt().coerceIn(0, 255) shl 16) or
                ((g * scale).roundToInt().coerceIn(0, 255) shl 8) or
                (b * scale).roundToInt().coerceIn(0, 255)
        }
        return out
    }

    /** The cell's count at the given color difference (each in -0.5..0.5), for tests and talkback. */
    fun countAt(cb: Float, cr: Float): Int = counts[cell(cb, cr)]

    companion object {
        /**
         * Cells across; the grid spans -0.5..0.5 on both axes, the full BT.709 range. Odd, so gray falls in the
         * middle of the center cell and not on an edge where rounding would split it.
         */
        const val SIZE = 97
        /**
         * Skin tones, in degrees counterclockwise from +Cb: the "I" line of analog video (123° on its U/V scope)
         * redrawn on these BT.709 axes.
         */
        const val SKIN_TONE_DEGREES = 134.5
        private const val MIN_ALPHA = 0.35f

        // BT.709 luma weights and the divisors that bring B-Y and R-Y into -0.5..0.5.
        private const val KR = 0.2126f
        private const val KG = 0.7152f
        private const val KB = 0.0722f
        private const val CB_DIV = 1.8556f
        private const val CR_DIV = 1.5748f

        /** Color differences of one gamma-encoded color, each channel 0..1: (Cb, Cr). */
        fun chroma(r: Float, g: Float, b: Float): Pair<Float, Float> {
            val y = KR * r + KG * g + KB * b
            return (b - y) / CB_DIV to (r - y) / CR_DIV
        }

        private fun cell(cb: Float, cr: Float): Int {
            val col = ((cb + 0.5f) * SIZE).toInt().coerceIn(0, SIZE - 1)
            val row = ((0.5f - cr) * SIZE).toInt().coerceIn(0, SIZE - 1)
            return row * SIZE + col
        }

        /** Reads RGBA bytes as [RgbHistogram.fromRgba] does, skipping pixels hidden by cutouts. */
        fun fromRgba(pixels: ByteBuffer): Vectorscope {
            val counts = IntArray(SIZE * SIZE)
            val sr = IntArray(SIZE * SIZE)
            val sg = IntArray(SIZE * SIZE)
            val sb = IntArray(SIZE * SIZE)
            var total = 0
            for (i in pixels.position() until pixels.limit() - 3 step 4) {
                if ((pixels.get(i + 3).toInt() and 255) < 128) continue
                val r = pixels.get(i).toInt() and 255
                val g = pixels.get(i + 1).toInt() and 255
                val b = pixels.get(i + 2).toInt() and 255
                // chroma() without a Pair per pixel.
                val y = KR * r + KG * g + KB * b
                val c = cell((b - y) / (255f * CB_DIV), (r - y) / (255f * CR_DIV))
                counts[c]++
                sr[c] += r
                sg[c] += g
                sb[c] += b
                total++
            }
            return Vectorscope(counts, sr, sg, sb, total)
        }
    }
}
