// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** White balance presets the camera offers without manual sensor control. */
enum class CameraWhiteBalance { AUTO, DAYLIGHT, CLOUDY, SHADE, TUNGSTEN, FLUORESCENT }

/** Flash modes of the built-in camera, in the order the button cycles through them. */
enum class CameraFlash { OFF, AUTO, ON }

/**
 * The manual ("pro") settings of the built-in camera; null means automatic. [focusDiopters]
 * is the lens focus distance as Camera2 gives it: 0 is infinity, larger is closer.
 */
data class ManualSettings(
    val iso: Int? = null,
    val exposureNs: Long? = null,
    val focusDiopters: Float? = null,
    val whiteBalance: CameraWhiteBalance = CameraWhiteBalance.AUTO,
) {
    /** Whether exposure is manual: Camera2 then needs both ISO and time, so the other one is taken from the last frame. */
    val manualExposure: Boolean get() = iso != null || exposureNs != null
}

/** Slider scales and labels for the manual controls; sliders run 0..1 on a logarithmic scale. */
object ManualCamera {
    /** Longest exposure offered: longer ones stall the preview and time out on many phones. */
    const val MAX_EXPOSURE_NS = 1_000_000_000L

    fun toSlider(value: Double, min: Double, max: Double): Float {
        if (max <= min || min <= 0) return 0f
        return ((ln(value.coerceIn(min, max)) - ln(min)) / (ln(max) - ln(min))).toFloat().coerceIn(0f, 1f)
    }

    fun fromSlider(position: Float, min: Double, max: Double): Double {
        if (max <= min || min <= 0) return min
        return exp(ln(min) + position.coerceIn(0f, 1f) * (ln(max) - ln(min)))
    }

    /** ISO rounded the way cameras show it: to 5 below 200, to 10 below 1000, to 50 above. */
    fun roundIso(iso: Double, min: Int, max: Int): Int {
        val step = when {
            iso < 200 -> 5
            iso < 1000 -> 10
            else -> 50
        }
        return ((iso / step).roundToInt() * step).coerceIn(min, max)
    }

    /**
     * An exposure time snapped to the nearest of the usual 1/3-stop shutter speeds
     * (1/8000 ... 1"), kept within [minNs]..[maxNs].
     */
    fun snapExposure(ns: Double, minNs: Long, maxNs: Long): Long {
        val best = SHUTTER_SPEEDS_NS.minByOrNull { kotlin.math.abs(ln(it.toDouble()) - ln(ns)) } ?: ns.roundToLong()
        return best.coerceIn(minNs, maxNs)
    }

    /** "1/250", "1/4", "0.5\"" or "1\"" for an exposure of [ns] nanoseconds. */
    fun formatExposure(ns: Long): String {
        val seconds = ns / 1e9
        if (seconds >= 0.3) {
            val rounded = (seconds * 10).roundToInt() / 10.0
            return if (rounded == rounded.toInt().toDouble()) "${rounded.toInt()}\"" else String.format(Locale.ROOT, "%.1f\"", rounded)
        }
        val denominator = 1 / seconds
        val shown = if (denominator < 10) (denominator * 10).roundToInt() / 10.0 else denominator.roundToInt().toDouble()
        return if (shown == shown.toInt().toDouble()) "1/${shown.toInt()}" else String.format(Locale.ROOT, "1/%.1f", shown)
    }

    /** Focus distance for display: "∞" at 0 diopters, else metres or centimetres. */
    fun formatFocus(diopters: Float): String {
        if (diopters <= 0.01f) return "∞"
        val metres = 1f / diopters
        return if (metres >= 1f) String.format(Locale.ROOT, "%.1f m", metres) else "${(metres * 100).roundToInt()} cm"
    }

    private val SHUTTER_SPEEDS_NS: List<Long> = listOf(
        8000, 6400, 5000, 4000, 3200, 2500, 2000, 1600, 1250, 1000, 800, 640, 500, 400, 320, 250, 200, 160,
        125, 100, 80, 60, 50, 40, 30, 25, 20, 15, 13, 10, 8, 6, 5, 4, 3,
    ).map { 1_000_000_000L / it } + listOf(400_000_000L, 500_000_000L, 600_000_000L, 800_000_000L, 1_000_000_000L)
}
