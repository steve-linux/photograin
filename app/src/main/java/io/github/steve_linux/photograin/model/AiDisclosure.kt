// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Whether an exported photo must say it was made in part by generative AI, as the EU AI Act
 * (Article 50) asks of images that such a system substantially changed. Only the object removal
 * ([RetouchType.REMOVE]) paints new pixels with a generative model; denoise, upscaling and
 * masks only refine what the camera recorded, so they are the "assistive" editing the Act leaves
 * out. Free of Android APIs so it can be tested on the JVM.
 */
object AiDisclosure {
    /** IPTC NewsCode for a photo partly replaced by a trained model's output. */
    const val COMPOSITE_WITH_AI = "http://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia"

    /** Share of the photo, filled by the model, from which the change counts as substantial. */
    const val SUBSTANTIAL_SHARE = 0.03

    /** Long edge of the grid the painted area is measured on: fine enough for a percent. */
    private const val GRID = 256

    /**
     * The share (0..1) of a [width] x [height] source that object removal fills. Overlapping
     * strokes count once.
     */
    fun generatedShare(spots: List<RetouchSpot>, width: Int, height: Int): Double {
        val strokes = spots.filter { it.type == RetouchType.REMOVE && it.opacity > 0f }.flatMap { it.strokes }
        if (strokes.isEmpty() || width <= 0 || height <= 0) return 0.0
        val k = GRID.toDouble() / max(width, height)
        val gw = (width * k).roundToInt().coerceAtLeast(1)
        val gh = (height * k).roundToInt().coerceAtLeast(1)
        // Grown by half a cell with a hard edge: the area the model fills, as in Removal.
        val grid = Removal.raster(strokes, intArrayOf(0, 0, width, height), width, height, gw, gh, grow = 0.5)
        val painted = grid.count { (it.toInt() and 0xFF) >= 128 }
        return painted.toDouble() / (gw * gh)
    }

    /** The IPTC digital source type to declare for [edit] on a [width] x [height] source, or null. */
    fun sourceType(edit: EditState, width: Int, height: Int): String? =
        if (generatedShare(edit.retouch, width, height) >= SUBSTANTIAL_SHARE) COMPOSITE_WITH_AI else null
}
