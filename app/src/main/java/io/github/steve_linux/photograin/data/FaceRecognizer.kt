// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import io.github.steve_linux.photograin.model.DetectedFace
import io.github.steve_linux.photograin.model.FaceAlignment
import io.github.steve_linux.photograin.model.FaceDetection
import io.github.steve_linux.photograin.model.FaceIndex
import io.github.steve_linux.photograin.model.ModelPack
import java.io.IOException
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Finds the faces in a photo and what tells them apart, with the two models of the faces pack
 * (see [ModelPack.FACES] and docs/MODELS.md) on the CPU, on the phone and offline: YuNet finds
 * each face and its eyes, nose and mouth corners, SFace turns the face, lined up on those
 * points, into 128 numbers that are alike for the same person.
 */
object FaceRecognizer {
    /** Thrown when the faces pack is not installed. */
    class MissingPack : IOException("The faces pack is not installed")

    private var detector = 0L
    private var recognizer = 0L

    fun isInstalled(context: Context) = ModelPacks.isInstalled(context, ModelPack.FACES)

    @Synchronized
    private fun load(context: Context) {
        if (!isInstalled(context)) {
            free()
            throw MissingPack()
        }
        if (detector != 0L && recognizer != 0L) return
        fun file(name: String) = ModelPacks.file(context, ModelPack.FACES, name)?.path ?: throw MissingPack()
        // Both read 0..255 as they are: YuNet in BGR, SFace in RGB.
        if (detector == 0L) {
            detector = SceneSegmenter.loadModel(file("yunet.ncnn.param"), file("yunet.ncnn.bin"), FaceDetection.SIZE, 0f, 1 / 255f, 12)
        }
        if (recognizer == 0L) {
            recognizer = SceneSegmenter.loadModel(file("sface.ncnn.param"), file("sface.ncnn.bin"), FaceAlignment.SIZE, 0f, 1 / 255f, 1)
        }
    }

    /** Frees the models, for instance after the pack was removed or the People view turned off. */
    @Synchronized
    fun free() {
        if (detector != 0L) SceneSegmenter.freeModel(detector)
        if (recognizer != 0L) SceneSegmenter.freeModel(recognizer)
        detector = 0L
        recognizer = 0L
    }

    /**
     * The faces in the upright picture [photo] that are large enough to recognize, with their
     * boxes as fractions of the picture. Blocking: call from a background thread. Throws
     * [MissingPack] without the faces pack.
     */
    @Synchronized
    fun analyze(context: Context, photo: Bitmap): List<FaceIndex.Found> {
        load(context)
        val faces = detectLoaded(photo).filter(FaceDetection::recognizable)
        val aligned = Bitmap.createBitmap(FaceAlignment.SIZE, FaceAlignment.SIZE, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        try {
            return faces.mapNotNull { face ->
                val t = FaceAlignment.transform(face.landmarks) ?: return@mapNotNull null
                aligned.eraseColor(0xFF000000.toInt())
                val matrix = Matrix().apply { setValues(floatArrayOf(t[0], t[1], t[2], t[3], t[4], t[5], 0f, 0f, 1f)) }
                Canvas(aligned).drawBitmap(photo, matrix, paint)
                val features = SceneSegmenter.runModel(recognizer, aligned)[0]
                val box = floatArrayOf(
                    (face.left / photo.width).coerceIn(0f, 1f),
                    (face.top / photo.height).coerceIn(0f, 1f),
                    ((face.left + face.width) / photo.width).coerceIn(0f, 1f),
                    ((face.top + face.height) / photo.height).coerceIn(0f, 1f),
                )
                FaceIndex.Found(box, features)
            }
        } finally {
            aligned.recycle()
        }
    }

    /**
     * The faces in the upright picture [photo], best first, with their boxes and five points in
     * its pixels. Blocking: call from a background thread. Throws [MissingPack] without the faces
     * pack.
     */
    @Synchronized
    fun detect(context: Context, photo: Bitmap): List<DetectedFace> {
        load(context)
        return detectLoaded(photo)
    }

    /** YuNet's faces in [photo], in its pixels; the models are loaded. */
    private fun detectLoaded(photo: Bitmap): List<DetectedFace> {
        val scale = FaceDetection.letterboxScale(photo.width, photo.height)
        val w = max(1, (photo.width * scale).roundToInt()).coerceAtMost(FaceDetection.SIZE)
        val h = max(1, (photo.height * scale).roundToInt()).coerceAtMost(FaceDetection.SIZE)
        val small = Bitmap.createScaledBitmap(photo, w, h, true)
        val pixels = IntArray(w * h)
        try {
            small.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (small !== photo) small.recycle()
        }
        val square = Bitmap.createBitmap(FaceDetection.SIZE, FaceDetection.SIZE, Bitmap.Config.ARGB_8888)
        val outputs = try {
            square.setPixels(FaceDetection.input(pixels, w, h), 0, FaceDetection.SIZE, 0, 0, FaceDetection.SIZE, FaceDetection.SIZE)
            SceneSegmenter.runModel(detector, square)
        } finally {
            square.recycle()
        }
        // The square's pixels to the photo's: the photo was scaled by w / width to fit.
        val back = photo.width / w.toFloat()
        return FaceDetection.decode(outputs).map { it.scaled(back) }
    }
}
