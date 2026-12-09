// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.render.RgbHistogram

/**
 * The histogram as Lightroom draws it: a dark backdrop, the three channels added together (light gray where all
 * three overlap, cyan, magenta or yellow where two do), a softened outline and two clipping triangles in the top
 * corners. Each triangle lights up in the color of the channels that clip; tapping either one shows the clipped
 * pixels on the photo (blue for blocked shadows, red for blown highlights).
 */
@Composable
internal fun HistogramGraph(
    histogram: RgbHistogram?,
    modifier: Modifier = Modifier,
    showClipping: Boolean = false,
    onClippingChange: ((Boolean) -> Unit)? = null,
    corner: Dp = 6.dp,
) {
    val data = remember(histogram) { histogram?.let(::HistogramShape) }
    val description = stringResource(R.string.histogram_rgb)
    val clippingLabel = stringResource(R.string.histogram_clipping)
    val clipState = if (data == null) "" else listOfNotNull(
        stringResource(R.string.histogram_clip_shadows).takeIf { data.shadowClip.any { it } },
        stringResource(R.string.histogram_clip_highlights).takeIf { data.highlightClip.any { it } },
    ).joinToString(" · ")
    val currentShow by rememberUpdatedState(showClipping)
    val currentChange by rememberUpdatedState(onClippingChange)
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .clip(shape)
            .background(BACKDROP, shape)
            .semantics {
                contentDescription = description
                if (clipState.isNotEmpty()) stateDescription = clipState
                if (onClippingChange != null) {
                    customActions = listOf(CustomAccessibilityAction(clippingLabel) { currentChange?.invoke(!currentShow); true })
                }
            }
            .then(
                if (onClippingChange == null) Modifier else Modifier.pointerInput(Unit) {
                    // Only the triangles answer a tap, with a generous target around each one.
                    detectTapGestures { pos ->
                        val target = TRIANGLE_TARGET.toPx()
                        if (pos.y <= target && (pos.x <= target || pos.x >= size.width - target)) {
                            currentChange?.invoke(!currentShow)
                        }
                    }
                },
            ),
    ) {
        // An offscreen layer, so the channels can be added to one another without lighting up the backdrop.
        Canvas(Modifier.fillMaxSize().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
            for (quarter in 1..3) {
                val x = size.width * quarter / 4f
                drawLine(GRID, Offset(x, 0f), Offset(x, size.height), strokeWidth = 1f)
            }
            val graph = data ?: return@Canvas
            val inset = TRIANGLE_SIZE.toPx() + 3.dp.toPx()
            val top = inset * 0.6f
            for ((index, color) in CHANNELS.withIndex()) {
                drawPath(graph.path(index, size.width, size.height, top), color, blendMode = BlendMode.Plus)
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val graph = data ?: return@Canvas
            drawTriangle(left = true, lit = graph.shadowClip, active = showClipping)
            drawTriangle(left = false, lit = graph.highlightClip, active = showClipping)
        }
    }
}

/** The channels smoothed and scaled once per histogram, ready to draw at any size. */
private class HistogramShape(h: RgbHistogram) {
    private val levels: Array<FloatArray>
    val shadowClip: BooleanArray
    val highlightClip: BooleanArray

    init {
        val channels = arrayOf(h.red, h.green, h.blue)
        val total = h.red.sum().coerceAtLeast(1)
        // A handful of pixels at the ends is noise; Lightroom lights the triangle for real clipping.
        val threshold = (total * CLIP_FRACTION).coerceAtLeast(1.0)
        shadowClip = BooleanArray(3) { channels[it][0] >= threshold }
        highlightClip = BooleanArray(3) { channels[it][255] >= threshold }
        val smoothed = channels.map { smooth(it) }
        // Scale to the tallest bin away from the ends, so clipped pixels do not flatten the rest of the graph.
        val peak = smoothed.maxOf { bins -> (2..253).maxOf { bins[it] } }.coerceAtLeast(1f)
        levels = Array(3) { c -> FloatArray(256) { i -> (smoothed[c][i] / peak).coerceAtMost(1f) } }
    }

    fun path(channel: Int, width: Float, height: Float, top: Float): Path {
        val bins = levels[channel]
        val usable = height - top
        return Path().apply {
            moveTo(0f, height)
            var prevX = 0f
            var prevY = height - bins[0] * usable
            lineTo(prevX, prevY)
            for (i in 1 until 256) {
                val x = i / 255f * width
                val y = height - bins[i] * usable
                // Through the midpoints: a soft outline without the steps of 256 bars.
                quadraticTo(prevX, prevY, (prevX + x) / 2, (prevY + y) / 2)
                prevX = x
                prevY = y
            }
            lineTo(prevX, prevY)
            lineTo(width, height)
            close()
        }
    }

    private fun smooth(bins: IntArray): FloatArray {
        val out = FloatArray(256)
        for (i in 0 until 256) {
            var sum = 0f
            var weight = 0f
            for (k in -2..2) {
                val j = i + k
                if (j !in 0..255) continue
                val w = KERNEL[k + 2]
                sum += bins[j] * w
                weight += w
            }
            out[i] = sum / weight
        }
        return out
    }
}

private fun DrawScope.drawTriangle(left: Boolean, lit: BooleanArray, active: Boolean) {
    val s = TRIANGLE_SIZE.toPx()
    val m = 4.dp.toPx()
    val path = Path().apply {
        if (left) {
            moveTo(m, m); lineTo(m + s, m); lineTo(m, m + s)
        } else {
            moveTo(size.width - m, m); lineTo(size.width - m - s, m); lineTo(size.width - m, m + s)
        }
        close()
    }
    val clipping = lit.any { it }
    val color = if (clipping) {
        Color(if (lit[0]) 1f else 0f, if (lit[1]) 1f else 0f, if (lit[2]) 1f else 0f)
    } else {
        TRIANGLE_OFF
    }
    drawPath(path, color)
    // A white outline while the photo shows the clipped pixels, as Lightroom frames the active triangle.
    if (active) drawPath(path, Color.White, style = Stroke(width = 1.5.dp.toPx()))
}

/** About 70% black, so the graph stays readable over a bright sky. */
private val BACKDROP = Color.Black.copy(alpha = 0.7f)
private val GRID = Color.White.copy(alpha = 0.08f)
private val TRIANGLE_OFF = Color.White.copy(alpha = 0.28f)

/** Added together, all three give a light gray and any two give cyan, magenta or yellow. */
private val CHANNELS = listOf(
    Color(0.66f, 0f, 0f),
    Color(0f, 0.66f, 0f),
    Color(0f, 0f, 0.66f),
)
private val KERNEL = floatArrayOf(1f, 4f, 6f, 4f, 1f)
private const val CLIP_FRACTION = 0.0002
private val TRIANGLE_SIZE = 8.dp
private val TRIANGLE_TARGET = 32.dp

/**
 * Taps with two fingers at once, as Lightroom does to show or hide the histogram over the photo.
 * It only watches: the pinch to zoom still gets every pointer.
 */
internal fun Modifier.twoFingerTap(onTap: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val origins = mutableMapOf(first.id to first.position)
        var moved = false
        val slop = viewConfiguration.touchSlop
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            for (change in event.changes) {
                if (change.pressed && change.id !in origins) origins[change.id] = change.position
                val origin = origins[change.id] ?: continue
                if (change.pressed && (change.position - origin).getDistance() > slop) moved = true
            }
            // A tap with two fingers is not also a one-finger tap on the photo (which hides the controls).
            if (origins.size == 2 && !moved) event.changes.filter { !it.pressed }.forEach { it.consume() }
            if (event.changes.none { it.pressed }) {
                val quick = event.changes.first().uptimeMillis - first.uptimeMillis < TWO_FINGER_TAP_MS
                if (origins.size == 2 && !moved && quick) onTap()
                break
            }
        }
    }
}

/**
 * While one finger holds a control inside [inPanel] (a slider being dragged), a second finger anywhere asks to
 * see the clipping on the photo, as in Lightroom for mobile. The second finger is kept from the photo below it,
 * so it does not also show the original or zoom.
 */
internal fun Modifier.secondFingerPeek(
    enabled: Boolean,
    inPanel: (Offset) -> Boolean,
    onPeek: (Boolean) -> Unit,
): Modifier = if (!enabled) this else pointerInput(Unit) {
    // Callers pass lambdas that read their state when called, so they need no restart here.
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        if (!inPanel(first.position)) return@awaitEachGesture
        var peeking = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val held = event.changes.any { it.id == first.id && it.pressed }
                val want = held && event.changes.count { it.pressed } >= 2
                if (want) event.changes.filter { it.id != first.id }.forEach { it.consume() }
                if (want != peeking) {
                    peeking = want
                    onPeek(want)
                }
                if (!held) break
            }
        } finally {
            if (peeking) onPeek(false)
        }
    }
}

private const val TWO_FINGER_TAP_MS = 350L
