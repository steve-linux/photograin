// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.media.FaceDetector
import android.util.Log
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.BrushRaster
import io.github.steve_linux.photograin.model.PhotoTraits
import io.github.steve_linux.photograin.model.PresetAdvisor
import io.github.steve_linux.photograin.model.SubjectMask
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Measures a photo for the preset recommendations, offline: colors and tones from the preview,
 * the sky with the bundled sky model, faces with Android's own face detector.
 */
object PhotoAnalyzer {
    private const val TAG = "PhotoAnalyzer"

    /** Long edge the faces are looked for at: enough for faces down to a few percent of the photo. */
    private const val FACE_LONG_EDGE = 640
    private const val MAX_FACES = 8

    /**
     * The traits of [preview], stored as [base] says. [sky] is the sky already found in this
     * preview, if any; otherwise it is looked for and handed to [onSky] so a sky mask can reuse it.
     * Blocking: call from a background thread.
     */
    fun analyze(
        context: Context,
        preview: Bitmap,
        base: BaseOrientation,
        sky: SubjectMask?,
        onSky: (SubjectMask) -> Unit,
    ): PhotoTraits {
        val skyMask = sky ?: runCatching { SkySelector.select(context, preview, base) }
            .onFailure { Log.w(TAG, "No sky for the recommendations", it) }
            .getOrNull()?.also(onSky)
        val grid = BrushRaster.size(preview.width, preview.height)
        val scaled = Bitmap.createScaledBitmap(preview, grid.width, grid.height, true)
        val pixels = IntArray(grid.width * grid.height)
        try {
            scaled.getPixels(pixels, 0, grid.width, 0, 0, grid.width, grid.height)
        } finally {
            if (scaled !== preview) scaled.recycle()
        }
        val skyData = skyMask?.let { if (it.width == grid.width && it.height == grid.height) it else it.resizedTo(grid.width, grid.height) }?.data
        val traits = PhotoTraits.measure(pixels, grid.width, grid.height, skyData)
        val faces = runCatching { faces(preview, base) }
            .onFailure { Log.w(TAG, "Cannot look for faces", it) }
            .getOrDefault(0 to 0f)
        return traits.copy(faces = faces.first, largestFace = faces.second)
    }

    /** How many faces the upright photo shows, and the area of the largest. */
    private fun faces(preview: Bitmap, base: BaseOrientation): Pair<Int, Float> {
        val scale = FACE_LONG_EDGE.toFloat() / max(preview.width, preview.height)
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (base.mirror) postScale(-1f, 1f)
            postRotate(90f * base.quarterTurns.mod(4))
        }
        val upright = Bitmap.createBitmap(preview, 0, 0, preview.width, preview.height, matrix, true)
        // The detector wants RGB 565 and an even width.
        val width = upright.width and 1.inv()
        val faceBitmap = Bitmap.createBitmap(max(2, width), upright.height, Bitmap.Config.RGB_565)
        try {
            Canvas(faceBitmap).drawBitmap(upright, 0f, 0f, null)
            val found = arrayOfNulls<FaceDetector.Face>(MAX_FACES)
            val count = FaceDetector(faceBitmap.width, faceBitmap.height, MAX_FACES).findFaces(faceBitmap, found)
            val confident = found.take(count).filterNotNull().filter { it.confidence() >= 0.4f }
            val largest = confident.maxOfOrNull { PresetAdvisor.faceArea(it.eyesDistance(), faceBitmap.width, faceBitmap.height) } ?: 0f
            return confident.size to (largest * 1000f).roundToInt() / 1000f
        } finally {
            faceBitmap.recycle()
            if (upright !== preview) upright.recycle()
        }
    }
}
