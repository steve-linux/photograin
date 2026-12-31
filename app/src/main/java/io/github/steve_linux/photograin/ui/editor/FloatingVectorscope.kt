// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.render.Vectorscope
import kotlin.math.roundToInt

/**
 * The vectorscope on its own over the photo, apart from the histogram: one finger moves it, two fingers pinch it
 * bigger or smaller, and the corner handle resizes it with one finger. It stays on the photo ([area], in pixels of
 * this box; the whole box when unknown), off the bands around it, and slides along [avoid] (the histogram's
 * corner) instead of covering it. Its place and size are kept for the next photo, as fractions of the free room so
 * it stays on the photo when the panels or the screen turn.
 */
@Composable
internal fun BoxScope.FloatingVectorscope(scope: Vectorscope?, area: Rect? = null, avoid: Rect? = null) {
    val context = LocalContext.current
    val prefs = remember(context) { Preferences(context) }
    var fx by remember { mutableFloatStateOf(prefs.scopePlace.first.coerceIn(0f, 1f)) }
    var fy by remember { mutableFloatStateOf(prefs.scopePlace.second.coerceIn(0f, 1f)) }
    var sideDp by remember { mutableFloatStateOf(prefs.scopeSize.takeIf { it > 0f } ?: DEFAULT_SIDE) }
    val save = { prefs.scopePlace = fx to fy; prefs.scopeSize = sideDp }
    val biggerLabel = stringResource(R.string.vectorscope_bigger)
    val smallerLabel = stringResource(R.string.vectorscope_smaller)
    val resizeLabel = stringResource(R.string.vectorscope_resize)

    BoxWithConstraints(Modifier.matchParentSize()) {
        val density = LocalDensity.current
        val px = density.density
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()
        val margin = MARGIN.value * px
        val minPx = MIN_SIDE * px
        val photo = (area ?: Rect(0f, 0f, boxW, boxH)).intersect(Rect(0f, 0f, boxW, boxH))
        // A gap from the photo's edges where there is room for it.
        val insetX = if (photo.width > minPx + 2 * margin) margin else 0f
        val insetY = if (photo.height > minPx + 2 * margin) margin else 0f
        val inner = Rect(photo.left + insetX, photo.top + insetY, photo.right - insetX, photo.bottom - insetY)
        val maxSide = (minOf(inner.width, inner.height) / px).coerceAtLeast(MIN_SIDE)
        val side = sideDp.coerceIn(MIN_SIDE, maxSide)
        val sidePx = side * px
        val roomX = (inner.width - sidePx).coerceAtLeast(0f)
        val roomY = (inner.height - sidePx).coerceAtLeast(0f)
        // On a photo too thin for it, centered across it.
        var x = inner.left + fx * roomX + minOf(0f, (inner.width - sidePx) / 2f)
        var y = inner.top + fy * roomY + minOf(0f, (inner.height - sidePx) / 2f)
        if (avoid != null && x < avoid.right && y < avoid.bottom && x + sidePx > avoid.left && y + sidePx > avoid.top) {
            // Out of the histogram's way by the shorter move that still keeps it on the photo.
            val right = (avoid.right - x).takeIf { avoid.right + sidePx <= inner.right + 0.5f }
            val down = (avoid.bottom - y).takeIf { avoid.bottom + sidePx <= inner.bottom + 0.5f }
            when {
                right != null && (down == null || right <= down) -> x = avoid.right
                down != null -> y = avoid.bottom
            }
        }
        val room by rememberUpdatedState(Triple(roomX, roomY, maxSide))

        fun resize(newSide: Float) {
            val (rx, ry, max) = room
            val old = sideDp.coerceIn(MIN_SIDE, max)
            val next = newSide.coerceIn(MIN_SIDE, max)
            // Grows about its own center: the free room shrinks as the side grows.
            val growPx = (next - old) * px
            sideDp = next
            val nrx = (rx - growPx).coerceAtLeast(0f)
            val nry = (ry - growPx).coerceAtLeast(0f)
            fx = if (nrx > 0f) ((fx * rx - growPx / 2f) / nrx).coerceIn(0f, 1f) else 0f
            fy = if (nry > 0f) ((fy * ry - growPx / 2f) / nry).coerceIn(0f, 1f) else 0f
        }

        Box(
            Modifier
                .offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                .size(side.dp)
                // Against the screen's edge a drag on it must not also be the system's Back gesture.
                .systemGestureExclusion()
                .semantics {
                    customActions = listOf(
                        CustomAccessibilityAction(biggerLabel) { resize(sideDp * 1.25f); save(); true },
                        CustomAccessibilityAction(smallerLabel) { resize(sideDp / 1.25f); save(); true },
                    )
                }
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (zoom != 1f) resize(sideDp * zoom)
                        val (rx, ry, _) = room
                        if (rx > 0f) fx = (fx + pan.x / rx).coerceIn(0f, 1f)
                        if (ry > 0f) fy = (fy + pan.y / ry).coerceIn(0f, 1f)
                    }
                }
                .pointerInput(Unit) {
                    // Saved when the fingers lift, not at each step of the gesture.
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.all { !it.pressed }) save()
                        }
                    }
                },
        ) {
            VectorscopeGraph(scope, Modifier.fillMaxSize(), corner = (side / 20f).coerceIn(6f, 12f).dp)
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(HANDLE)
                    // Android excludes at most 200 dp of each edge: the handle first, since it sits by the edge.
                    .systemGestureExclusion()
                    .semantics { customActions = listOf(CustomAccessibilityAction(resizeLabel) { resize(sideDp * 1.25f); save(); true }) }
                    .pointerInput(Unit) {
                        detectDragGestures(onDragEnd = { save() }, onDragCancel = { save() }) { change, drag ->
                            change.consume()
                            // The handle follows the finger: the top left corner stays where it is.
                            val (rx, ry, max) = room
                            val left = fx * rx
                            val top = fy * ry
                            val next = (sideDp + (drag.x + drag.y) / 2f / px).coerceIn(MIN_SIDE, max)
                            val growPx = (next - sideDp.coerceIn(MIN_SIDE, max)) * px
                            sideDp = next
                            val nrx = rx - growPx
                            val nry = ry - growPx
                            fx = if (nrx > 0f) (left / nrx).coerceIn(0f, 1f) else 0f
                            fy = if (nry > 0f) (top / nry).coerceIn(0f, 1f) else 0f
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Outlined.OpenInFull,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.8f),
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = 90f }
                        .background(Color.Black.copy(alpha = 0.35f), CircleShape)
                        .padding(2.dp),
                )
            }
        }
    }
}

private const val DEFAULT_SIDE = 140f
private const val MIN_SIDE = 88f
private val MARGIN = 8.dp
private val HANDLE = 32.dp
