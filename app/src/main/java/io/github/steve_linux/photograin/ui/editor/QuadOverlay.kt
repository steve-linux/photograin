// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.graphics.Bitmap
import android.graphics.Matrix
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.model.Quad

/**
 * The four perspective points over the uncorrected photo drawn in [imageRect]; each corner is
 * dragged by itself with one finger. Two fingers zoom and pan the photo (one finger pans when
 * zoomed in, away from the corners), a double tap zooms in or back out. While a corner is
 * dragged a magnifier shows the photo under it, since the finger hides it.
 *
 * [space] maps the screen to the source photo and [bitmap] is that photo, for the magnifier.
 */
@Composable
fun QuadOverlay(
    quad: Quad,
    imageRect: RectF,
    space: MaskSpace,
    bitmap: Bitmap?,
    zoomed: Boolean,
    onChange: (Quad) -> Unit,
    onTransform: (centroid: Offset, pan: Offset, zoom: Float) -> Unit,
    onDoubleTap: (Offset) -> Unit,
) {
    val currentQuad by rememberUpdatedState(quad)
    val currentRect by rememberUpdatedState(imageRect)
    val currentZoomed by rememberUpdatedState(zoomed)
    val currentChange by rememberUpdatedState(onChange)
    val currentTransform by rememberUpdatedState(onTransform)
    val currentDoubleTap by rememberUpdatedState(onDoubleTap)
    var corner by remember { mutableStateOf<Int?>(null) }
    // Where the dragging finger is, to keep the magnifier out of its way.
    var finger by remember { mutableStateOf<Offset?>(null) }
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG) }

    fun screen(r: RectF, x: Float, y: Float) = Offset(r.left + x * r.width(), r.top + y * r.height())

    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                val reach = 36.dp.toPx()
                var lastTapTime = 0L
                var lastTapAt = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val r = currentRect
                    val nearest = currentQuad.points.withIndex()
                        .minBy { (_, xy) -> (screen(r, xy.first, xy.second) - down.position).getDistance() }
                    val hit = nearest.index.takeIf {
                        (screen(r, nearest.value.first, nearest.value.second) - down.position).getDistance() <= reach
                    }
                    if (hit != null) {
                        // One finger on a corner: move it, following the finger at any zoom.
                        down.consume()
                        corner = hit
                        finger = down.position
                        val start = Offset(nearest.value.first, nearest.value.second)
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val c = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                if (c.positionChanged()) {
                                    val d = c.position - down.position
                                    val rr = currentRect
                                    finger = c.position
                                    currentChange(currentQuad.withPoint(hit, start.x + d.x / rr.width(), start.y + d.y / rr.height()))
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } finally {
                            corner = null
                            finger = null
                        }
                        return@awaitEachGesture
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
        val p = quad.points.map { (x, y) -> screen(imageRect, x, y) }
        drawQuad(p, corner, 1f)

        val active = corner
        val touch = finger
        if (active != null && touch != null) {
            drawMagnifier(p[active], touch, space, bitmap, paint) { drawQuad(p, active, it) }
        }
    }
}

private fun DrawScope.drawQuad(p: List<Offset>, corner: Int?, scale: Float) {
    val outline = Path().apply {
        moveTo(p[0].x, p[0].y)
        for (k in 1..3) lineTo(p[k].x, p[k].y)
        close()
    }
    drawPath(outline, Color.Black.copy(alpha = 0.5f), style = Stroke(3.dp.toPx() / scale))
    drawPath(outline, Color.White, style = Stroke(1.5.dp.toPx() / scale))
    // Lines through the middle of opposite sides, which will end up level and upright.
    val guide = Color.White.copy(alpha = 0.45f)
    drawLine(guide, (p[0] + p[3]) / 2f, (p[1] + p[2]) / 2f, strokeWidth = 1.dp.toPx() / scale)
    drawLine(guide, (p[0] + p[1]) / 2f, (p[3] + p[2]) / 2f, strokeWidth = 1.dp.toPx() / scale)
    if (scale != 1f) return
    for ((k, c) in p.withIndex()) {
        // The corner being dragged is shown in the magnifier: here only a thin ring.
        if (k == corner) {
            drawCircle(Color.White.copy(alpha = 0.6f), radius = 18.dp.toPx(), center = c, style = Stroke(1.dp.toPx()))
            continue
        }
        val r = 12.dp.toPx()
        drawCircle(Color.Black.copy(alpha = 0.35f), radius = r + 2.dp.toPx(), center = c)
        drawCircle(Color.White, radius = r, center = c, style = Stroke(2.5.dp.toPx()))
        drawCircle(Color.White, radius = 1.5.dp.toPx(), center = c)
    }
}

/**
 * A round magnifier in a top corner showing the photo around [target], with a crosshair on it;
 * [overlay] draws the lines or points on top, given the magnification.
 */
internal fun DrawScope.drawMagnifier(
    target: Offset,
    touch: Offset,
    space: MaskSpace,
    bitmap: Bitmap?,
    paint: Paint,
    overlay: DrawScope.(scale: Float) -> Unit,
) {
    val radius = 64.dp.toPx()
    val margin = 12.dp.toPx()
    val magnify = 3f
    // Top left, unless the finger is there: then top right.
    val leftCenter = Offset(margin + radius, margin + radius)
    val rightCenter = Offset(size.width - margin - radius, margin + radius)
    val center = if ((touch - leftCenter).getDistance() < radius * 2.2f) rightCenter else leftCenter

    drawCircle(Color.Black.copy(alpha = 0.4f), radius = radius + 3.dp.toPx(), center = center)
    val circle = Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, radius)) }
    clipPath(circle) {
        drawRect(Color.Black)
        withTransform({
            translate(center.x, center.y)
            scale(magnify, magnify, Offset.Zero)
            translate(-target.x, -target.y)
        }) {
            if (bitmap != null && !bitmap.isRecycled) {
                val matrix = localBitmapToScreen(space, target, bitmap)
                if (matrix != null) drawIntoCanvas { it.nativeCanvas.drawBitmap(bitmap, matrix, paint) }
            }
            overlay(magnify)
        }
    }
    // Crosshair on the exact point.
    val arm = 10.dp.toPx()
    val gap = 3.dp.toPx()
    for (color in listOf(Color.Black.copy(alpha = 0.6f), Color.White)) {
        val w = if (color == Color.White) 1.dp.toPx() else 3.dp.toPx()
        drawLine(color, Offset(center.x - arm, center.y), Offset(center.x - gap, center.y), w)
        drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + arm, center.y), w)
        drawLine(color, Offset(center.x, center.y - arm), Offset(center.x, center.y - gap), w)
        drawLine(color, Offset(center.x, center.y + gap), Offset(center.x, center.y + arm), w)
    }
    drawCircle(Color.White, radius = radius, center = center, style = Stroke(2.dp.toPx()))
}

/**
 * Bitmap pixels -> screen near [at]: the full mapping (orientation, lens correction) is not
 * affine everywhere, but across the few pixels the magnifier shows it is, so it is sampled at
 * three nearby points.
 */
private fun localBitmapToScreen(space: MaskSpace, at: Offset, bitmap: Bitmap): Matrix? {
    val d = 24f
    val screen = listOf(at, at + Offset(d, 0f), at + Offset(0f, d))
    val src = FloatArray(6)
    val dst = FloatArray(6)
    for ((k, s) in screen.withIndex()) {
        val (x, y) = space.toSource(s)
        src[2 * k] = (x * bitmap.width).toFloat()
        src[2 * k + 1] = (y * bitmap.height).toFloat()
        dst[2 * k] = s.x
        dst[2 * k + 1] = s.y
    }
    return Matrix().takeIf { it.setPolyToPoly(src, 0, dst, 0, 3) }
}
