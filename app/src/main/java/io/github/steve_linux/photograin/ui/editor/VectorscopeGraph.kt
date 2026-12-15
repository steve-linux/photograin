// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.render.Vectorscope
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * The vectorscope beside the histogram: a dark disc where each color of the photo is a spot, its angle the hue and
 * its distance from the center the saturation, painted in the colors that made it. The boxes mark red, magenta,
 * blue, cyan, green and yellow at 75%, the dashed line the skin tones. A tap doubles the scale, for the pale colors
 * of most photos that gather near the center.
 */
@Composable
internal fun VectorscopeGraph(
    scope: Vectorscope?,
    modifier: Modifier = Modifier,
    corner: Dp = 6.dp,
) {
    var zoomed by rememberSaveable { mutableStateOf(false) }
    val image = remember(scope) { scope?.let(::scopeImage) }
    val description = stringResource(R.string.vectorscope_description)
    val zoomLabel = stringResource(R.string.vectorscope_zoom)
    val shape = RoundedCornerShape(corner)
    Box(
        modifier
            .clip(shape)
            .background(SCOPE_BACKDROP, shape)
            .semantics {
                contentDescription = description
                if (zoomed) stateDescription = zoomLabel
                customActions = listOf(CustomAccessibilityAction(zoomLabel) { zoomed = !zoomed; true })
            }
            .pointerInput(Unit) { detectTapGestures { zoomed = !zoomed } },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = min(size.width, size.height) / 2f - 2.dp.toPx()
            val center = Offset(size.width / 2f, size.height / 2f)
            val zoom = if (zoomed) 2f else 1f
            // Color differences (each -0.5..0.5) to the screen: the full range fills the disc at 1×.
            val unit = radius * 2f * zoom
            fun at(cb: Float, cr: Float) = Offset(center.x + cb * unit, center.y - cr * unit)

            drawCircle(DISC, radius, center)
            drawCircle(GRATICULE, radius, center, style = Stroke(1f))
            drawCircle(GRATICULE, radius / 2f, center, style = Stroke(1f))
            drawLine(GRATICULE, Offset(center.x - radius, center.y), Offset(center.x + radius, center.y), 1f)
            drawLine(GRATICULE, Offset(center.x, center.y - radius), Offset(center.x, center.y + radius), 1f)

            val disc = Path().apply { addOval(Rect(center, radius)) }
            clipPath(disc) {
                // The skin tone line, from the center outwards.
                val skin = Math.toRadians(Vectorscope.SKIN_TONE_DEGREES)
                drawLine(
                    SKIN_LINE,
                    center,
                    Offset(center.x + (cos(skin) * radius).toFloat(), center.y - (sin(skin) * radius).toFloat()),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx())),
                )
                image?.let { bitmap ->
                    val side = unit
                    drawImage(
                        bitmap,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(bitmap.width, bitmap.height),
                        dstOffset = IntOffset((center.x - side / 2f).toInt(), (center.y - side / 2f).toInt()),
                        dstSize = IntSize(side.toInt(), side.toInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
                val box = 4.dp.toPx()
                for (target in TARGETS) {
                    val (cb, cr) = Vectorscope.chroma(target.red * 0.75f, target.green * 0.75f, target.blue * 0.75f)
                    val p = at(cb, cr)
                    drawRect(
                        target.copy(alpha = 0.8f),
                        topLeft = Offset(p.x - box / 2f, p.y - box / 2f),
                        size = Size(box, box),
                        style = Stroke(1.dp.toPx()),
                    )
                }
            }
        }
    }
}

private fun scopeImage(scope: Vectorscope): ImageBitmap {
    val bitmap = Bitmap.createBitmap(Vectorscope.SIZE, Vectorscope.SIZE, Bitmap.Config.ARGB_8888)
    bitmap.setPixels(scope.toArgb(), 0, Vectorscope.SIZE, 0, 0, Vectorscope.SIZE, Vectorscope.SIZE)
    return bitmap.asImageBitmap()
}

/** As the histogram's backdrop, so the two read as one instrument. */
private val SCOPE_BACKDROP = Color.Black.copy(alpha = 0.7f)
private val DISC = Color.White.copy(alpha = 0.04f)
private val GRATICULE = Color.White.copy(alpha = 0.16f)
private val SKIN_LINE = Color(0xFFE8B89A).copy(alpha = 0.55f)
private val TARGETS = listOf(
    Color.Red, Color.Magenta, Color.Blue, Color.Cyan, Color.Green, Color.Yellow,
)
