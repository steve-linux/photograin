// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas

/**
 * The "Visualize spots" view over the photo: [view], made from the source as stored, drawn
 * where [space] puts the source on screen, and black where the photo has nothing of it.
 */
@Composable
internal fun SpotViewOverlay(view: Bitmap, space: MaskSpace) {
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val black = remember { Paint().apply { color = android.graphics.Color.BLACK } }
    Canvas(Modifier.fillMaxSize()) {
        val corners = listOf(0.0 to 0.0, 1.0 to 0.0, 1.0 to 1.0, 0.0 to 1.0).map { (x, y) -> space.toScreen(x, y) }
        val w = view.width.toFloat()
        val h = view.height.toFloat()
        val matrix = Matrix()
        val src = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        val dst = FloatArray(8)
        corners.forEachIndexed { i, c -> dst[2 * i] = c.x; dst[2 * i + 1] = c.y }
        if (!matrix.setPolyToPoly(src, 0, dst, 0, 4)) return@Canvas
        drawIntoCanvas { canvas ->
            val c = canvas.nativeCanvas
            c.save()
            c.clipRect(space.rect)
            c.drawRect(space.rect, black)
            c.drawBitmap(view, matrix, paint)
            c.restore()
        }
    }
}
