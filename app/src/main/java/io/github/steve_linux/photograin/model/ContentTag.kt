// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable

/**
 * What a photo shows, as the scene model of the masks pack finds it (see [SceneParsing]): each
 * tag is the sum of some of its ADE20K classes ([classes], 1 based as the model numbers them),
 * found when they cover at least [share] of the photo. [SUNSET] and [LOW_LIGHT] come from the
 * colors instead.
 */
@Serializable
enum class ContentTag(val classes: IntArray, val share: Float = 0.04f) {
    PEOPLE(intArrayOf(13), 0.015f),
    SKY(intArrayOf(3), 0.05f),
    SUNSET(IntArray(0)),
    WATER(intArrayOf(22, 61, 105, 110, 114, 129)),
    SEA(intArrayOf(27)),
    BEACH(intArrayOf(47), 0.05f),
    VEGETATION(intArrayOf(5, 10, 18, 30, 73), 0.08f),
    FLOWERS(intArrayOf(67), 0.02f),
    MOUNTAINS(intArrayOf(17, 69)),
    BUILDINGS(intArrayOf(2, 26, 49, 62, 80, 85), 0.06f),
    STREET(intArrayOf(7, 12, 88, 137), 0.05f),
    VEHICLES(intArrayOf(21, 81, 84, 91, 103, 117, 128), 0.02f),
    BOATS(intArrayOf(77, 104), 0.02f),
    ANIMALS(intArrayOf(127), 0.02f),
    FOOD(intArrayOf(121, 143), 0.03f),

    // ceiling, bed, sofa, cabinet, chair, table, curtain, shelf, rug, armchair, wardrobe, lamp, bookcase
    INDOOR(intArrayOf(6, 8, 24, 11, 20, 16, 19, 25, 29, 31, 36, 37, 63), 0.12f),
    LOW_LIGHT(IntArray(0));
}

object ContentAnalysis {
    /** The scene model's classes, 151 with "other" first. */
    const val CLASSES = SceneParsing.LANDSCAPE_CLASSES

    /** Below this mean brightness (0..1) a photo is dark: night, a dim room. */
    const val DARK = 0.16f

    /**
     * The tags of a photo from the scene model's [logits] (n x n x [CLASSES], channels last)
     * and the photo's [colors] on the same n x n grid (ARGB).
     */
    fun tags(logits: FloatArray, n: Int, colors: IntArray): List<ContentTag> {
        require(logits.size == n * n * CLASSES) { "Expected ${n * n * CLASSES} values, got ${logits.size}" }
        require(colors.size == n * n)
        val counts = IntArray(CLASSES)
        val best = IntArray(n * n)
        for (p in 0 until n * n) {
            val o = p * CLASSES
            var top = 0
            for (c in 1 until CLASSES) if (logits[o + c] > logits[o + top]) top = c
            counts[top]++
            best[p] = top
        }
        val pixels = (n * n).toFloat()
        val found = ContentTag.entries.filter { tag ->
            tag.classes.isNotEmpty() && tag.classes.sumOf { counts[it] } / pixels >= tag.share
        }.toMutableList()

        var luma = 0.0
        for (c in colors) luma += brightness(c)
        if (luma / colors.size < DARK) found += ContentTag.LOW_LIGHT

        // A sunset: a warm sky, clearly more red than blue, with some light left in it.
        if (ContentTag.SKY in found) {
            var r = 0.0
            var b = 0.0
            var l = 0.0
            var sky = 0
            for (p in best.indices) if (best[p] == 3) {
                val c = colors[p]
                r += (c shr 16 and 255) / 255.0
                b += (c and 255) / 255.0
                l += brightness(c)
                sky++
            }
            if (sky > 0 && r / sky > b / sky * 1.25 && l / sky > 0.2) found += ContentTag.SUNSET
        }
        return found.sorted()
    }

    private fun brightness(c: Int): Double =
        (0.2126 * (c shr 16 and 255) + 0.7152 * (c shr 8 and 255) + 0.0722 * (c and 255)) / 255.0
}
