// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.MutableIntState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/** Fewest and most columns a photo grid can be pinched to. */
val GRID_COLUMNS = 2..7

/**
 * Two fingers change how many photos a grid shows per row, as in Lightroom: spreading them gives
 * fewer, larger photos, pinching more, smaller ones. One finger still scrolls and taps.
 */
fun Modifier.pinchColumns(columns: MutableIntState): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var scale = 1f
        do {
            // Seen before the grid, so a two-finger gesture neither scrolls nor taps a photo.
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.count { it.pressed } >= 2) {
                scale *= event.calculateZoom()
                event.changes.forEach { it.consume() }
                val step = PinchStep.of(scale)
                if (step != 0) {
                    columns.intValue = (columns.intValue - step).coerceIn(GRID_COLUMNS)
                    scale = 1f
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

/** How far a pinch has to go for one column more or less. */
object PinchStep {
    private const val SPREAD = 1.25f
    private const val PINCH = 0.8f

    /** +1 for one column fewer (spread), -1 for one more (pinch), 0 while in between. */
    fun of(scale: Float): Int = when {
        scale >= SPREAD -> 1
        scale <= PINCH -> -1
        else -> 0
    }
}
