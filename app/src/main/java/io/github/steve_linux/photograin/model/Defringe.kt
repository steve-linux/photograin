// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Manual fringe removal, as Lightroom's Defringe: purple and green fringes along high-contrast
 * edges lose their color, each within a hue range the person sets, with an amount that also
 * widens the edges it reaches. Hues are in degrees (HSV); amounts are 0..1.
 */
@Serializable
data class Defringe(
    val purpleAmount: Float = 0f,
    val purpleHueLow: Float = PURPLE_LOW,
    val purpleHueHigh: Float = PURPLE_HIGH,
    val greenAmount: Float = 0f,
    val greenHueLow: Float = GREEN_LOW,
    val greenHueHigh: Float = GREEN_HIGH,
) {
    val isActive: Boolean
        get() = purpleAmount > 0f || greenAmount > 0f

    /** This, with amounts in 0..1 and each hue range inside its own colors and at least [MIN_SPAN] wide. */
    fun sanitized(): Defringe {
        val (pl, ph) = range(purpleHueLow, purpleHueHigh, PURPLE_HUES)
        val (gl, gh) = range(greenHueLow, greenHueHigh, GREEN_HUES)
        return Defringe(
            purpleAmount = purpleAmount.coerceIn(0f, 1f),
            purpleHueLow = pl,
            purpleHueHigh = ph,
            greenAmount = greenAmount.coerceIn(0f, 1f),
            greenHueLow = gl,
            greenHueHigh = gh,
        )
    }

    /**
     * The eyedropper: the fringe color among [pixels] (r, g, b in 0..1, three per pixel) sets the
     * hue range of its color around it, and turns that color's removal on if it was off.
     * Null when none of the pixels is a clearly purple or green color.
     */
    fun pick(pixels: FloatArray): Defringe? {
        val purple = HueSum()
        val green = HueSum()
        val hsv = FloatArray(3)
        for (i in 0 until pixels.size / 3) {
            rgbToHsv(pixels[3 * i], pixels[3 * i + 1], pixels[3 * i + 2], hsv)
            val hue = hsv[0]
            val saturation = hsv[1]
            if (saturation < MIN_PICK_SATURATION || hsv[2] < MIN_PICK_VALUE) continue
            // The most colorful pixels count most: a fringe is a thin line among neutral ones.
            val weight = saturation * saturation
            when (hue) {
                in PURPLE_HUES -> purple.add(hue, weight)
                in GREEN_HUES -> green.add(hue, weight)
            }
        }
        if (purple.weight == 0.0 && green.weight == 0.0) return null
        return if (purple.weight >= green.weight) {
            val (low, high) = around(purple.mean(), PURPLE_HUES)
            copy(purpleAmount = max(purpleAmount, PICK_AMOUNT), purpleHueLow = low, purpleHueHigh = high)
        } else {
            val (low, high) = around(green.mean(), GREEN_HUES)
            copy(greenAmount = max(greenAmount, PICK_AMOUNT), greenHueLow = low, greenHueHigh = high)
        }
    }

    private class HueSum {
        var x = 0.0
        var y = 0.0
        var weight = 0.0

        fun add(hue: Float, w: Float) {
            val a = Math.toRadians(hue.toDouble())
            x += cos(a) * w
            y += sin(a) * w
            weight += w
        }

        fun mean(): Float = ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    companion object {
        /** The hues the purple range can cover: from blue to magenta. */
        val PURPLE_HUES = 220f..340f

        /** The hues the green range can cover: from yellow-green to cyan. */
        val GREEN_HUES = 60f..180f

        /**
         * Default ranges: wide enough to catch the usual fringes with the amount alone, as the
         * automatic removal does. Green fringes in particular run from yellow-green (about 80)
         * to blue-green (about 160), so a narrow default misses most of them.
         */
        const val PURPLE_LOW = 250f
        const val PURPLE_HIGH = 320f
        const val GREEN_LOW = 80f
        const val GREEN_HIGH = 160f

        /** The narrowest hue range, in degrees. */
        const val MIN_SPAN = 10f

        /** Half the width of the range the eyedropper sets around the picked hue. */
        const val PICK_HALF_SPAN = 20f

        /** The amount the eyedropper turns on when that color's removal was off. */
        const val PICK_AMOUNT = 0.5f

        private const val MIN_PICK_SATURATION = 0.12f
        private const val MIN_PICK_VALUE = 0.08f

        private fun range(low: Float, high: Float, hues: ClosedFloatingPointRange<Float>): Pair<Float, Float> {
            var lo = min(low, high).coerceIn(hues.start, hues.endInclusive - MIN_SPAN)
            var hi = max(low, high).coerceIn(hues.start + MIN_SPAN, hues.endInclusive)
            if (hi - lo < MIN_SPAN) {
                val mid = ((lo + hi) / 2).coerceIn(hues.start + MIN_SPAN / 2, hues.endInclusive - MIN_SPAN / 2)
                lo = mid - MIN_SPAN / 2
                hi = mid + MIN_SPAN / 2
            }
            return lo to hi
        }

        private fun around(hue: Float, hues: ClosedFloatingPointRange<Float>): Pair<Float, Float> {
            val span = 2 * PICK_HALF_SPAN
            val low = (hue - PICK_HALF_SPAN).coerceIn(hues.start, hues.endInclusive - span)
            return low to low + span
        }

        /** Hue in degrees, saturation and value in 0..1, as the shader's rgbToHsv. */
        internal fun rgbToHsv(r: Float, g: Float, b: Float, out: FloatArray) {
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            val delta = maxC - minC
            val hue = when {
                delta <= 1e-6f -> 0f
                maxC == r -> 60f * (((g - b) / delta) % 6f)
                maxC == g -> 60f * ((b - r) / delta + 2f)
                else -> 60f * ((r - g) / delta + 4f)
            }
            out[0] = if (hue < 0f) hue + 360f else hue
            out[1] = if (maxC <= 0f) 0f else delta / maxC
            out[2] = maxC
        }
    }
}
