// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.model.Guide
import io.github.steve_linux.photograin.model.GuidedUpright

/** Verticals and horizontals are told apart by color, so it shows how each line will be taken. */
private val VerticalColor = Color(0xFF4FC3F7)
private val HorizontalColor = Color(0xFFFFD54F)

/**
 * The Guided Upright lines over the uncorrected photo drawn in [imageRect]. One finger drawn
 * across the photo adds a line (up to four), one finger on an end moves it. Two fingers zoom and
 * pan (one finger pans when zoomed in and all four lines are drawn), a double tap zooms in or back
 * out. While a line is drawn or an end dragged a magnifier shows the photo under the finger.
 */
@Composable
fun GuidesOverlay(
    guides: List<Guide>,
    imageRect: RectF,
    space: MaskSpace,
    bitmap: Bitmap?,
    zoomed: Boolean,
    onChange: (List<Guide>) -> Unit,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: (Offset) -> Unit,
) {
    val currentGuides by rememberUpdatedState(guides)
    val currentRect by rememberUpdatedState(imageRect)
    val currentZoomed by rememberUpdatedState(zoomed)
    val currentChange by rememberUpdatedState(onChange)
    val currentTransform by rememberUpdatedState(onTransform)
    val currentDoubleTap by rememberUpdatedState(onDoubleTap)
    // The end being moved, as (line, end), and where the finger is.
    var active by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var finger by remember { mutableStateOf<Offset?>(null) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }

    fun screen(r: RectF, x: Float, y: Float) = Offset(r.left + x * r.width(), r.top + y * r.height())
    fun ends(r: RectF, g: Guide) = listOf(screen(r, g.x0, g.y0), screen(r, g.x1, g.y1))

    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                val reach = 32.dp.toPx()
                val shortest = 24.dp.toPx()
                var lastTapTime = 0L
                var lastTapAt = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val r = currentRect
                    // The nearest end of any line, if within reach.
                    var hit: Pair<Int, Int>? = null
                    var best = reach
                    for ((i, g) in currentGuides.withIndex()) {
                        for ((e, p) in ends(r, g).withIndex()) {
                            val d = (p - down.position).getDistance()
                            if (d <= best) { best = d; hit = i to e }
                        }
                    }
                    val onPhoto = down.position.x in r.left..r.right && down.position.y in r.top..r.bottom
                    val drawing = hit == null && onPhoto && currentGuides.size < GuidedUpright.MAX_GUIDES
                    if (hit != null || drawing) {
                        down.consume()
                        // A new line starts as a point under the finger, its far end following it.
                        val startGuides = currentGuides
                        val fx = (down.position.x - r.left) / r.width()
                        val fy = (down.position.y - r.top) / r.height()
                        val target = hit ?: (startGuides.size to 1)
                        val base = if (hit != null) startGuides else startGuides + Guide(fx, fy, fx, fy)
                        val startEnd = base[target.first].let { g -> if (target.second == 0) Offset(g.x0, g.y0) else Offset(g.x1, g.y1) }
                        active = target
                        finger = down.position
                        var lines = base
                        var dragged = false
                        var cancelled = false
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                // A second finger while drawing: the user wants to zoom, not draw.
                                if (drawing && event.changes.count { it.pressed } > 1) { cancelled = true; break }
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (c.positionChanged()) {
                                    val d = c.position - down.position
                                    if (d.getDistance() > viewConfiguration.touchSlop) dragged = true
                                    val rr = currentRect
                                    finger = c.position
                                    val moved = lines[target.first].withEnd(
                                        target.second, startEnd.x + d.x / rr.width(), startEnd.y + d.y / rr.height(),
                                    )
                                    lines = lines.toMutableList().also { it[target.first] = moved }
                                    if (dragged) currentChange(lines)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } finally {
                            active = null
                            finger = null
                        }
                        if (drawing) {
                            val g = lines.last()
                            val length = (screen(currentRect, g.x1, g.y1) - screen(currentRect, g.x0, g.y0)).getDistance()
                            // Too short or abandoned: no line, and a quick touch may be half a double tap.
                            if (cancelled || length < shortest) {
                                currentChange(startGuides)
                                if (!dragged && !cancelled) {
                                    val now = down.uptimeMillis
                                    if (now - lastTapTime < viewConfiguration.doubleTapTimeoutMillis &&
                                        (down.position - lastTapAt).getDistance() < 48.dp.toPx()
                                    ) {
                                        currentDoubleTap(down.position)
                                        lastTapTime = 0L
                                    } else {
                                        lastTapTime = now
                                        lastTapAt = down.position
                                    }
                                }
                            } else {
                                currentChange(lines)
                                lastTapTime = 0L
                            }
                        }
                        if (!cancelled) return@awaitEachGesture
                    }
                    // Elsewhere: two fingers zoom and pan, one pans when zoomed in, a tap may be a double tap.
                    var moved = false
                    var multi = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed > 1) multi = true
                        val pan = event.calculatePan()
                        val zoom = event.calculateZoom()
                        if (!moved) {
                            val c = event.changes.firstOrNull { it.id == down.id }
                            if (multi || (c != null && (c.position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                                moved = true
                            }
                        }
                        if (moved && (multi || currentZoomed) && (pan != Offset.Zero || zoom != 1f)) {
                            currentTransform(event.calculateCentroid(useCurrent = true), pan, zoom)
                            event.changes.forEach { it.consume() }
                        }
                    }
                    if (!moved) {
                        val now = down.uptimeMillis
                        if (now - lastTapTime < viewConfiguration.doubleTapTimeoutMillis &&
                            (down.position - lastTapAt).getDistance() < 48.dp.toPx()
                        ) {
                            currentDoubleTap(down.position)
                            lastTapTime = 0L
                        } else {
                            lastTapTime = now
                            lastTapAt = down.position
                        }
                    } else {
                        lastTapTime = 0L
                    }
                }
            },
    ) {
        val frameW = imageRect.width().toDouble()
        val frameH = imageRect.height().toDouble()
        val lines = guides.map { g -> ends(imageRect, g) to g.isVertical(frameW, frameH) }
        drawGuides(lines, active, 1f)
        val a = active
        val touch = finger
        if (a != null && touch != null && a.first < lines.size) {
            val target = lines[a.first].first[a.second]
            drawMagnifier(target, touch, space, bitmap, paint) { drawGuides(lines, a, it) }
        }
    }
}

private fun DrawScope.drawGuides(lines: List<Pair<List<Offset>, Boolean>>, active: Pair<Int, Int>?, scale: Float) {
    for ((i, line) in lines.withIndex()) {
        val (p, vertical) = line
        val color = if (vertical) VerticalColor else HorizontalColor
        drawLine(Color.Black.copy(alpha = 0.5f), p[0], p[1], strokeWidth = 3.5.dp.toPx() / scale)
        drawLine(color, p[0], p[1], strokeWidth = 1.5.dp.toPx() / scale)
        if (scale != 1f) continue
        for ((e, c) in p.withIndex()) {
            // The end being moved is shown in the magnifier: here only a thin ring.
            if (active == i to e) {
                drawCircle(Color.White.copy(alpha = 0.6f), radius = 16.dp.toPx(), center = c, style = Stroke(1.dp.toPx()))
                continue
            }
            val r = 9.dp.toPx()
            drawCircle(Color.Black.copy(alpha = 0.35f), radius = r + 2.dp.toPx(), center = c)
            drawCircle(color, radius = r, center = c, style = Stroke(2.5.dp.toPx()))
        }
    }
}
