// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import kotlin.math.abs

/** The three primaries the Calibration panel moves, in the order of the working space's channels. */
enum class Primary { RED, GREEN, BLUE }

/** Hue (-1 toward the previous hue, +1 toward the next) and saturation (-1..1) of one primary. */
@Serializable
data class PrimaryShift(val hue: Float = 0f, val saturation: Float = 0f) {
    val isNeutral get() = hue == 0f && saturation == 0f
}

/**
 * Lightroom's Calibration panel: a green-magenta tint of the shadows and the hue and saturation
 * of the red, green and blue primaries. It changes how the photo's colors are read in the first
 * place, so it runs on linear values before every other color control, and grays stay gray.
 */
@Serializable
data class Calibration(
    /** -1 green .. +1 magenta, in the shadows only. */
    val shadowTint: Float = 0f,
    val red: PrimaryShift = PrimaryShift(),
    val green: PrimaryShift = PrimaryShift(),
    val blue: PrimaryShift = PrimaryShift(),
) {
    val isNeutral get() = shadowTint == 0f && primariesNeutral
    val primariesNeutral get() = red.isNeutral && green.isNeutral && blue.isNeutral

    operator fun get(primary: Primary) = when (primary) {
        Primary.RED -> red
        Primary.GREEN -> green
        Primary.BLUE -> blue
    }

    fun with(primary: Primary, shift: PrimaryShift) = when (primary) {
        Primary.RED -> copy(red = shift)
        Primary.GREEN -> copy(green = shift)
        Primary.BLUE -> copy(blue = shift)
    }

    /**
     * Row-major 3x3 matrix on linear working-space values. Each primary adds a term that acts
     * in proportion to how much that channel stands above the other two (zero on grays, so
     * white maps to white): its hue moves it toward the next primary (+: red toward yellow,
     * green toward cyan, blue toward magenta, as in Lightroom) or the previous one, and its
     * saturation moves it away from or toward the gray of the same luminance under [luma].
     */
    fun matrix(luma: DoubleArray): DoubleArray {
        val m = Mat3.IDENTITY.copyOf()
        for (primary in Primary.entries) {
            val shift = this[primary]
            if (shift.isNeutral) continue
            val i = primary.ordinal
            val next = (i + 1) % 3
            val previous = (i + 2) % 3
            val hue = shift.hue.coerceIn(-1f, 1f).toDouble()
            val saturation = shift.saturation.coerceIn(-1f, 1f).toDouble()
            val toward = if (hue > 0) next else previous
            // Where the change goes: hue moves channel i into its neighbor, saturation away from gray.
            val u = DoubleArray(3) { c ->
                val turn = HUE_AMOUNT * abs(hue) * ((if (c == toward) 1.0 else 0.0) - (if (c == i) 1.0 else 0.0))
                val sat = SATURATION_AMOUNT * saturation * ((if (c == i) 1.0 else 0.0) - luma[i])
                turn + sat
            }
            // How much of it: channel i minus the mean of the other two.
            val v = DoubleArray(3) { c -> if (c == i) 1.0 else -0.5 }
            for (r in 0 until 3) for (c in 0 until 3) m[r * 3 + c] += u[r] * v[c]
        }
        return m
    }

    companion object {
        /** Share of a primary moved into its neighbor at hue ±1 (red at +1 turns about 20° toward yellow). */
        const val HUE_AMOUNT = 0.25
        const val SATURATION_AMOUNT = 0.5
        /** About how far, in degrees, a primary turns at hue ±1; only for the sliders' colors. */
        const val MAX_HUE_DEGREES = 20.0
        /** Largest per-channel change of the shadow tint, in linear gain. */
        const val SHADOW_TINT_GAIN = 0.25f

        /** Linear RGB gains of the tint at full strength in the shadows; luminance stays put. */
        fun shadowTintGains(tint: Float, luma: DoubleArray): FloatArray {
            val k = SHADOW_TINT_GAIN * tint.coerceIn(-1f, 1f)
            val gains = doubleArrayOf(1.0 + k, 1.0 - k, 1.0 + k)
            val y = gains[0] * luma[0] + gains[1] * luma[1] + gains[2] * luma[2]
            return FloatArray(3) { (gains[it] / y).toFloat() }
        }
    }
}
