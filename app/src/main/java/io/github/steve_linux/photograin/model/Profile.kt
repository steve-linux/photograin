// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

/**
 * The rendering every other adjustment starts from, as Lightroom's profiles are: one of
 * [Profiles.BUILT_IN] by [id], or an imported .cube table ([lutId], shown as [name]).
 * [amount] scales it, from 0 (off) to 2 (twice as strong).
 */
@Serializable
data class Profile(
    val id: String = Profiles.DEFAULT,
    val lutId: String? = null,
    val name: String? = null,
    val amount: Float = 1f,
) {
    val isDefault get() = lutId == null && id == Profiles.DEFAULT
    val isActive get() = !isDefault && amount > 0f

    companion object {
        const val MAX_AMOUNT = 2f
    }
}

/** A built-in profile: [transform] maps an encoded RGB color (0..1) to its rendering. */
class BuiltInProfile(
    val id: String,
    /** Creative profiles give a look; the others only a starting point for color and tone. */
    val creative: Boolean,
    /** Turns the photo black and white. */
    val monochrome: Boolean = false,
    val transform: (FloatArray) -> FloatArray,
)

/**
 * Photograin's own profiles, written from scratch as tone and color transforms: none is
 * derived from another program's profiles. Each is baked into a 3D table on first use.
 */
object Profiles {
    const val DEFAULT = "color"

    private const val LUT_SIZE = 33

    val BUILT_IN: List<BuiltInProfile> = listOf(
        BuiltInProfile(DEFAULT, creative = false) { it },
        BuiltInProfile("neutral", creative = false) { c ->
            saturate(contrast(c, -0.3f), 0.88f)
        },
        BuiltInProfile("landscape", creative = false) { c ->
            val v = contrast(c, 0.15f)
            hueAdjust(v) { hue, sat, value ->
                // Greens and blues gain color; skies darken a little for depth.
                val green = band(hue, 110f, 50f)
                val blue = band(hue, 215f, 40f)
                Triple(hue, sat * (1f + 0.25f * green + 0.2f * blue), value * (1f - 0.06f * blue * sat))
            }.let { saturate(it, 1.08f) }
        },
        BuiltInProfile("portrait", creative = false) { c ->
            val v = contrast(c, -0.1f)
            hueAdjust(v) { hue, sat, value ->
                // Skin tones lose some saturation and gain light; reds lean a touch to orange.
                val skin = band(hue, 25f, 30f)
                val red = band(hue, 0f, 20f)
                Triple(hue + 4f * red, sat * (1f - 0.12f * skin), value * (1f + 0.04f * skin))
            }.let { saturate(it, 0.96f) }
        },
        BuiltInProfile("vivid", creative = false) { c ->
            saturate(contrast(c, 0.28f), 1.32f)
        },
        BuiltInProfile("monochrome", creative = false, monochrome = true) { c ->
            gray(contrast(c, 0.1f), 0.40f, 0.45f, 0.15f)
        },
        BuiltInProfile("vintage", creative = true) { c ->
            val v = saturate(contrast(c, -0.1f), 0.72f)
            fade(tone(v, shadows = floatArrayOf(0.03f, 0.01f, -0.02f), highlights = floatArrayOf(0.04f, 0.02f, -0.05f)), 0.07f, 0.94f)
        },
        BuiltInProfile("cinematic", creative = true) { c ->
            val v = saturate(contrast(c, 0.12f), 0.9f)
            tone(v, shadows = floatArrayOf(-0.04f, 0.015f, 0.05f), highlights = floatArrayOf(0.05f, 0.015f, -0.04f))
        },
        BuiltInProfile("warm_film", creative = true) { c ->
            val v = saturate(contrast(c, 0.08f), 0.92f)
            fade(tone(v, shadows = floatArrayOf(-0.01f, 0.02f, 0.0f), highlights = floatArrayOf(0.05f, 0.025f, -0.03f)), 0.04f, 0.97f)
        },
        BuiltInProfile("cool_modern", creative = true) { c ->
            val v = saturate(contrast(c, 0.16f), 0.84f)
            tone(v, shadows = floatArrayOf(-0.02f, 0.0f, 0.04f), highlights = floatArrayOf(-0.02f, 0.01f, 0.03f))
        },
        BuiltInProfile("bw_contrast", creative = true, monochrome = true) { c ->
            // Like a red filter: blue skies go dark, skin goes light.
            contrast(gray(c, 0.6f, 0.35f, 0.05f), 0.45f)
        },
        BuiltInProfile("sepia", creative = true, monochrome = true) { c ->
            val g = gray(contrast(c, 0.05f), 0.35f, 0.5f, 0.15f)
            val y = fade(g, 0.05f, 0.96f)[0]
            floatArrayOf(y + 0.10f * y * (1 - y) * 2, y + 0.02f * y * (1 - y) * 2, y - 0.12f * y * (1 - y) * 2).also(::clamp)
        },
    )

    fun builtIn(id: String): BuiltInProfile? = BUILT_IN.firstOrNull { it.id == id }

    private val cache = ConcurrentHashMap<String, CubeLut>()

    /** The table of the built-in profile [id], or null for the default one or an unknown id. */
    fun lut(id: String): CubeLut? {
        if (id == DEFAULT) return null
        cache[id]?.let { return it }
        val profile = builtIn(id) ?: return null
        return bake(profile.transform).also { cache[id] = it }
    }

    /** Samples [transform] on a [LUT_SIZE]³ grid, red varying fastest as in .cube files. */
    internal fun bake(transform: (FloatArray) -> FloatArray): CubeLut {
        val n = LUT_SIZE
        val data = FloatArray(n * n * n * 3)
        var i = 0
        val rgb = FloatArray(3)
        for (b in 0 until n) for (g in 0 until n) for (r in 0 until n) {
            rgb[0] = r / (n - 1f)
            rgb[1] = g / (n - 1f)
            rgb[2] = b / (n - 1f)
            val out = transform(rgb.copyOf())
            data[i++] = out[0].coerceIn(0f, 1f)
            data[i++] = out[1].coerceIn(0f, 1f)
            data[i++] = out[2].coerceIn(0f, 1f)
        }
        return CubeLut(null, n, data)
    }

    // --- Building blocks, on encoded values -----------------------------------------------------

    private fun luma(c: FloatArray) = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]

    private fun clamp(c: FloatArray) {
        for (i in 0..2) c[i] = c[i].coerceIn(0f, 1f)
    }

    /** An S curve around mid gray ([k] > 0) or its inverse, applied to luminance to keep hues. */
    private fun contrast(c: FloatArray, k: Float): FloatArray {
        val y = luma(c)
        if (y <= 1e-5f) return c.copyOf()
        val e = 2.0.pow(k.toDouble()).toFloat()
        val curved = if (y < 0.5f) 0.5f * (2 * y).pow(e) else 1 - 0.5f * (2 - 2 * y).pow(e)
        val ratio = curved / y
        // Near white, scaling would clip one channel first: blend toward an additive shift.
        val out = FloatArray(3) { c[it] * ratio }
        val over = (out.max() - 1f).coerceAtLeast(0f)
        if (over > 0f) for (i in 0..2) out[i] = c[i] + (curved - y)
        clamp(out)
        return out
    }

    private fun saturate(c: FloatArray, s: Float): FloatArray {
        val y = luma(c)
        return FloatArray(3) { y + (c[it] - y) * s }.also(::clamp)
    }

    private fun gray(c: FloatArray, r: Float, g: Float, b: Float): FloatArray {
        val y = (c[0] * r + c[1] * g + c[2] * b).coerceIn(0f, 1f)
        return floatArrayOf(y, y, y)
    }

    /** Lifts black to [black] and lowers white to [white], as faded prints do. */
    private fun fade(c: FloatArray, black: Float, white: Float) =
        FloatArray(3) { black + c[it] * (white - black) }

    /** Adds [shadows] to the dark tones and [highlights] to the bright ones (split toning). */
    private fun tone(c: FloatArray, shadows: FloatArray, highlights: FloatArray): FloatArray {
        val y = luma(c)
        val ws = (1 - y) * (1 - y)
        val wh = y * y
        return FloatArray(3) { c[it] + shadows[it] * ws + highlights[it] * wh }.also(::clamp)
    }

    /** Weight (0..1) of [hue] in a band centered on [center] degrees, [width] wide on each side. */
    private fun band(hue: Float, center: Float, width: Float): Float {
        var d = abs(hue - center) % 360f
        if (d > 180f) d = 360f - d
        return exp(-(d / width) * (d / width) * 1.5f)
    }

    /** Applies [f] to hue (degrees), saturation and value. */
    private fun hueAdjust(c: FloatArray, f: (Float, Float, Float) -> Triple<Float, Float, Float>): FloatArray {
        val max = c.max()
        val min = c.min()
        if (max <= 1e-5f || max - min <= 1e-5f) return c.copyOf()
        val d = max - min
        var h = when (max) {
            c[0] -> 60f * (((c[1] - c[2]) / d) % 6f)
            c[1] -> 60f * ((c[2] - c[0]) / d + 2f)
            else -> 60f * ((c[0] - c[1]) / d + 4f)
        }
        if (h < 0f) h += 360f
        val (h2, s2, v2) = f(h, d / max, max)
        return hsvToRgb(((h2 % 360f) + 360f) % 360f, s2.coerceIn(0f, 1f), v2.coerceIn(0f, 1f))
    }

    private fun hsvToRgb(h: Float, s: Float, v: Float): FloatArray {
        val c = v * s
        val x = c * (1 - abs((h / 60f) % 2f - 1))
        val m = v - c
        val (r, g, b) = when ((h / 60f).toInt()) {
            0 -> Triple(c, x, 0f)
            1 -> Triple(x, c, 0f)
            2 -> Triple(0f, c, x)
            3 -> Triple(0f, x, c)
            4 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return floatArrayOf(r + m, g + m, b + m)
    }
}
