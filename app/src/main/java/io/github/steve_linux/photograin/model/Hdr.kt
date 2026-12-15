// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tanh

/**
 * HDR editing, as Lightroom's HDR mode: with [Adjustments.hdr] on, light pushed above SDR white
 * (by exposure, whites, highlights or a mask) is kept instead of clipping, up to
 * [Adjustments.hdrHeadroom] stops, and [Adjustments.hdrHighlights] lifts the brightest SDR areas
 * into that range, for photos that have no light above white of their own.
 *
 * The edit is always rendered twice from one pass of the pipeline: an SDR picture, where the light
 * above white rolls off smoothly ([shoulder]) instead of clipping, and per pixel how many stops
 * brighter the HDR picture is ([stops]). That pair is exactly an Ultra HDR JPEG: the SDR picture is
 * its base image, the stops are its gain map. Screens and viewers without HDR show the base image.
 *
 * Kept in step with the color shader (Shaders.COLOR), which works on the same numbers.
 */
object Hdr {
    /** The sliders of [Params] that belong to HDR, shown only while it is on. */
    val SLIDERS = setOf("hdrHeadroom", "hdrHighlights")

    const val MIN_HEADROOM = 1f
    const val MAX_HEADROOM = 4f
    const val DEFAULT_HEADROOM = 2f
    const val DEFAULT_HIGHLIGHTS = 0.5f

    /** Where the SDR roll-off starts, on the sRGB curve: below it the SDR picture is unchanged. */
    const val KNEE = 0.9f

    /** Encoded luminance where [Adjustments.hdrHighlights] starts lifting, and where it reaches all of the headroom. */
    const val LIFT_START = 0.55f

    /** The gain map is stored at half the width and height of the photo, as phone cameras do. */
    const val GAIN_MAP_SCALE = 2

    /**
     * An SDR channel value [x] (sRGB curve, may be above 1 when pushed past white) rolled into
     * 0..1: unchanged up to [KNEE], then a tanh shoulder with the same slope at the knee.
     */
    fun shoulder(x: Float): Float {
        if (x <= KNEE) return x
        val room = 1f - KNEE
        return KNEE + room * tanh((x - KNEE) / room)
    }

    /**
     * Stops of gain from the SDR picture to the HDR one for a pixel whose luminance before the
     * roll-off was [hdrLinear] and after it [sdrLinear] (both linear light), with [encodedLuma]
     * the SDR luminance on the sRGB curve: what the roll-off took away, plus the lift of the
     * brightest areas, at most [headroom].
     */
    fun stops(hdrLinear: Float, sdrLinear: Float, encodedLuma: Float, headroom: Float, highlights: Float): Float {
        val kept = max(0f, log2(max(hdrLinear, 1e-5f) / max(sdrLinear, 1e-5f)))
        val t = ((encodedLuma - LIFT_START) / (1f - LIFT_START)).coerceIn(0f, 1f)
        val bright = t * t * (3f - 2f * t)
        return (kept + highlights * headroom * bright * bright).coerceIn(0f, headroom)
    }

    /** Linear light for an sRGB-encoded value, continued past 1 by the same curve. */
    fun toLinear(c: Float): Float = if (c < 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)

    /** Brightness ratio of the HDR picture at full headroom, the Ultra HDR "max content boost". */
    fun maxBoost(headroom: Float): Float = 2f.pow(headroom.coerceIn(MIN_HEADROOM, MAX_HEADROOM))

    /** A gain map value (0..1, gamma 1) for [stops] of gain within [headroom]. */
    fun encodeGain(stops: Float, headroom: Float): Float = (stops / headroom).coerceIn(0f, 1f)

    /** The HDR linear value a viewer rebuilds from an SDR linear value and its gain map [code]. */
    fun applyGain(sdrLinear: Float, code: Float, headroom: Float): Float =
        sdrLinear * exp(code * headroom * ln(2f))

    private fun log2(x: Float) = ln(x) / ln(2f)
}
