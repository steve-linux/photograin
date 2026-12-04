// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.max
import kotlin.math.min

/**
 * What the recommendations look at in a photo, measured on its small preview, on the device.
 * Values are fractions 0..1 unless said otherwise.
 */
data class PhotoTraits(
    val meanLuminance: Float = 0.5f,
    /** Darkest and brightest luminance, leaving out the extreme 2 % at either end. */
    val lowLuminance: Float = 0.05f,
    val highLuminance: Float = 0.95f,
    /** Pixels burnt to white. */
    val clippedHighlights: Float = 0f,
    /** Mean saturation, as in HSV. */
    val saturation: Float = 0.3f,
    /** Red minus blue over the photo, -1..1: above 0 the photo is warm, below cool. */
    val warmth: Float = 0f,
    /** Saturated greens: grass, leaves. */
    val greenery: Float = 0f,
    /** The part covered by sky, or null when it is not known. */
    val sky: Float? = null,
    /** Of the sky, the part in sunset colors (red, orange, pink). */
    val skyWarm: Float = 0f,
    val faces: Int = 0,
    /** Area of the largest face, as a fraction of the photo. */
    val largestFace: Float = 0f,
) {
    val range: Float get() = highLuminance - lowLuminance

    companion object {
        /**
         * Measures [pixels] (ARGB, [width] x [height]). [sky], if known, is the sky's strength
         * per pixel (0..255) at the same size. Faces are found elsewhere and set with copy().
         */
        fun measure(pixels: IntArray, width: Int, height: Int, sky: ByteArray? = null): PhotoTraits {
            val n = width * height
            require(pixels.size >= n && n > 0)
            val histogram = IntArray(256)
            var lumSum = 0.0
            var satSum = 0.0
            var warmSum = 0.0
            var clipped = 0
            var green = 0
            var skySum = 0.0
            var skyWarmSum = 0.0
            for (i in 0 until n) {
                val c = pixels[i]
                val r = (c shr 16 and 0xFF) / 255f
                val g = (c shr 8 and 0xFF) / 255f
                val b = (c and 0xFF) / 255f
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                histogram[(l * 255f + 0.5f).toInt().coerceIn(0, 255)]++
                lumSum += l
                val s = MaskRange.saturationOf(r, g, b)
                satSum += s
                if (l > 0.98f) clipped++
                val h = MaskRange.hueOf(r, g, b)
                if (s > 0.2f && l > 0.08f && h in 0.17f..0.45f) green++
                val w = sky?.let { (it[i].toInt() and 0xFF) / 255f } ?: 0f
                // The sky's own color says nothing about a cast; judge the rest.
                warmSum += (r - b) * (1f - w)
                if (w > 0f) {
                    skySum += w
                    val sunset = s > 0.2f && (h < 0.13f || h > 0.88f)
                    if (sunset) skyWarmSum += w
                }
            }
            val ground = n - skySum
            return PhotoTraits(
                meanLuminance = (lumSum / n).toFloat(),
                lowLuminance = percentile(histogram, n, 0.02f),
                highLuminance = percentile(histogram, n, 0.98f),
                clippedHighlights = clipped.toFloat() / n,
                saturation = (satSum / n).toFloat(),
                warmth = if (ground > 0.5) (warmSum / ground).toFloat() else 0f,
                greenery = green.toFloat() / n,
                sky = sky?.let { (skySum / n).toFloat() },
                skyWarm = if (skySum > 0.0) (skyWarmSum / skySum).toFloat() else 0f,
            )
        }

        private fun percentile(histogram: IntArray, n: Int, p: Float): Float {
            val target = p * n
            var seen = 0
            for (i in histogram.indices) {
                seen += histogram[i]
                if (seen >= target) return i / 255f
            }
            return 1f
        }
    }
}

/** Why a preset is recommended, shown next to it. */
enum class SuggestionReason {
    SKY, SUNSET, PORTRAIT, CLOSE_UP, GREENERY, DARK, FLAT, DULL, COLORLESS, HARSH, WARM_CAST, COOL_CAST, ANY,
}

/** A recommended preset, by id in [Preset.ALL_BUILT_IN]. */
data class Suggestion(val presetId: String, val reason: SuggestionReason) {
    val preset: Preset? get() = Preset.ALL_BUILT_IN[presetId]
}

/**
 * Picks built-in presets that suit a photo from its [PhotoTraits]: simple, readable rules
 * rather than a learned model, so every suggestion comes with its reason and nothing leaves
 * the device. People and landscape presets are suggested only with the masks pack installed.
 */
object PresetAdvisor {
    const val MAX = 5

    fun suggest(traits: PhotoTraits, masksPack: Boolean = false): List<Suggestion> {
        val scored = mutableListOf<Pair<Suggestion, Float>>()
        fun add(key: String, reason: SuggestionReason, score: Float) {
            scored += Suggestion(Preset.builtInId(key), reason) to score
        }

        val sky = traits.sky ?: 0f
        val sunset = sky >= 0.08f && traits.skyWarm >= 0.3f
        if (sky >= 0.08f) {
            if (sunset) {
                add("sky_sunset", SuggestionReason.SUNSET, 0.9f)
            } else {
                add("sky_blue", SuggestionReason.SKY, 0.7f + sky)
            }
            if (sky >= 0.2f) add("sky_dramatic", SuggestionReason.SKY, 0.55f + sky)
        }

        if (traits.faces > 0) {
            add("subject_pop", SuggestionReason.PORTRAIT, 0.85f)
            add("background_blur", SuggestionReason.PORTRAIT, 0.8f)
            if (masksPack && traits.largestFace >= 0.01f) add("skin_smooth", SuggestionReason.CLOSE_UP, 0.75f)
            if (masksPack && traits.largestFace >= 0.04f) add("eyes_bright", SuggestionReason.CLOSE_UP, 0.65f)
            if (traits.meanLuminance < 0.35f) add("subject_light", SuggestionReason.DARK, 0.8f)
        }

        if (traits.meanLuminance < 0.3f) add("bright", SuggestionReason.DARK, 0.85f - traits.meanLuminance)
        if (traits.range < 0.55f && traits.lowLuminance > 0.08f) add("clear", SuggestionReason.FLAT, 0.75f)
        if (traits.saturation < 0.05f) {
            add("bw_contrast", SuggestionReason.COLORLESS, 0.75f)
        } else if (traits.saturation < 0.15f) {
            add("vivid", SuggestionReason.DULL, 0.7f)
        }
        if (traits.clippedHighlights > 0.05f || (traits.lowLuminance < 0.02f && traits.highLuminance > 0.98f)) {
            add("soft", SuggestionReason.HARSH, 0.6f)
        }
        if (!sunset && traits.warmth > 0.12f) add("cool", SuggestionReason.WARM_CAST, 0.55f)
        if (traits.warmth < -0.08f) add("warm", SuggestionReason.COOL_CAST, 0.55f)
        if (traits.greenery >= 0.2f) {
            if (masksPack) add("greenery", SuggestionReason.GREENERY, 0.7f) else add("vivid", SuggestionReason.GREENERY, 0.5f)
        }

        // Always a few to choose from.
        add("subject_pop", SuggestionReason.ANY, 0.2f)
        add("film", SuggestionReason.ANY, 0.15f)
        add("vivid", SuggestionReason.ANY, 0.1f)

        return scored.sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.presetId }
            .take(MAX)
    }

    /** Area of a face whose eyes are [eyesDistance] apart, in a photo of [width] x [height]. */
    fun faceArea(eyesDistance: Float, width: Int, height: Int): Float {
        // A face is about 2.5 eye distances wide and 3 tall.
        val area = 2.5f * eyesDistance * 3f * eyesDistance
        return min(1f, area / max(1, width * height))
    }
}
