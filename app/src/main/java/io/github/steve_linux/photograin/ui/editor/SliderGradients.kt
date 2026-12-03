// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.ui.graphics.Color
import io.github.steve_linux.photograin.model.HslBand

/**
 * Track colors for sliders that move a color: they show which way the photo shifts, as the
 * color sliders of desktop and mobile photo editors do. Plain sliders get none.
 */
internal object SliderGradients {
    private val neutral = Color(0xFF8C8C8C)

    /** Cooler (blue) to warmer (yellow). */
    val temperature = listOf(Color(0xFF3B78D8), Color(0xFFB9C3CC), Color(0xFFE6C449))

    /** Green to magenta. */
    val tint = listOf(Color(0xFF3FAE55), Color(0xFFBDBDBD), Color(0xFFC94FB8))

    /** Gray to vivid colors. */
    val saturation = listOf(neutral, Color(0xFFD9534A), Color(0xFFE8B832), Color(0xFF45A85C), Color(0xFF3E84D6))

    /** The whole color wheel, for hue sliders that span 0..360°. */
    val hueWheel = (0..6).map { Color.hsv(it * 60f % 360f, 0.75f, 0.9f) }

    /** Black to white, for luminance mixes. */
    val luminance = listOf(Color(0xFF151515), Color(0xFFEDEDED))

    fun forParam(id: String): List<Color>? = when (id) {
        "temperature" -> temperature
        "tint" -> tint
        "vibrance", "saturation" -> saturation
        else -> null
    }

    /** Center hue, in degrees, of each band of the color mixer. */
    fun bandHue(band: HslBand): Float = when (band) {
        HslBand.RED -> 0f
        HslBand.ORANGE -> 30f
        HslBand.YELLOW -> 60f
        HslBand.GREEN -> 120f
        HslBand.AQUA -> 180f
        HslBand.BLUE -> 240f
        HslBand.PURPLE -> 275f
        HslBand.MAGENTA -> 320f
    }

    /** From the previous band's hue, through this one, to the next: where the Hue slider moves it. */
    fun bandHueShift(band: HslBand): List<Color> {
        val bands = HslBand.entries
        val center = bandHue(band)
        val before = bandHue(bands[(band.ordinal + bands.size - 1) % bands.size])
        val after = bandHue(bands[(band.ordinal + 1) % bands.size])
        // Hue shifts move at most halfway to each neighbor.
        fun toward(target: Float): Float {
            var delta = target - center
            if (delta > 180f) delta -= 360f
            if (delta < -180f) delta += 360f
            return ((center + delta / 2f) % 360f + 360f) % 360f
        }
        return listOf(Color.hsv(toward(before), 0.8f, 0.9f), Color.hsv(center, 0.8f, 0.9f), Color.hsv(toward(after), 0.8f, 0.9f))
    }

    /** Gray to the band's full color. */
    fun bandSaturation(band: HslBand): List<Color> =
        listOf(Color.hsv(bandHue(band), 0.05f, 0.6f), Color.hsv(bandHue(band), 0.9f, 0.9f))

    /** The band's color from dark to light. */
    fun bandLuminance(band: HslBand): List<Color> =
        listOf(Color.hsv(bandHue(band), 0.8f, 0.18f), Color.hsv(bandHue(band), 0.75f, 0.85f), Color.hsv(bandHue(band), 0.25f, 1f))
}
