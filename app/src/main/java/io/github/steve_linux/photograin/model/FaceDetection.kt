// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * A face found in a photo: its box and the five points the face recognizer aligns on (the
 * eye on the left of the picture, the other eye, the nose tip, the mouth corner on the left,
 * the other corner), all in pixels of the picture the detector saw.
 */
class DetectedFace(
    val score: Float,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    /** x0, y0, x1, y1... for the five points. */
    val landmarks: FloatArray,
) {
    init {
        require(landmarks.size == 10)
    }

    /** The same face in a picture [factor] times as large. */
    fun scaled(factor: Float) = DetectedFace(
        score, left * factor, top * factor, width * factor, height * factor,
        FloatArray(10) { landmarks[it] * factor },
    )
}

/**
 * Turns what YuNet (the faces pack's detector, see docs/MODELS.md) computes into faces, as
 * OpenCV's FaceDetectorYN does: the model sees a [SIZE] square and, for each cell of three grids
 * (8, 16 and 32 pixels), says how likely a face is centered there, its box and its five points.
 */
object FaceDetection {
    /** The side of the square YuNet sees. */
    const val SIZE = 640

    /** The grids the model's 12 outputs describe, in their order (class, object, box, points for each). */
    val STRIDES = intArrayOf(8, 16, 32)

    /** A face below this score is not kept: OpenCV's default, which leaves out most false faces. */
    const val MIN_SCORE = 0.9f

    /** Two faces that overlap more than this (intersection over union) are the same face. */
    const val NMS_OVERLAP = 0.3f

    /**
     * Faces smaller than this, in pixels of the square, are left out: too few pixels to tell who
     * they are.
     */
    const val MIN_SIDE = 14f

    /** How the photo sits in the square: scaled by [scale] to fit, at the top left, the rest black. */
    fun letterboxScale(width: Int, height: Int): Float = SIZE.toFloat() / max(width, height)

    /**
     * The faces in YuNet's [outputs] (cls, obj, bbox, kps, each for strides 8, 16 and 32, as the
     * model gives them), best first, without overlaps, in pixels of the square.
     */
    fun decode(outputs: Array<FloatArray>, minScore: Float = MIN_SCORE): List<DetectedFace> {
        require(outputs.size == 12) { "YuNet gives 12 outputs" }
        val found = mutableListOf<DetectedFace>()
        for ((k, stride) in STRIDES.withIndex()) {
            val cols = SIZE / stride
            val cells = cols * (SIZE / stride)
            val cls = outputs[k]
            val obj = outputs[3 + k]
            val box = outputs[6 + k]
            val kps = outputs[9 + k]
            require(cls.size == cells && obj.size == cells && box.size == cells * 4 && kps.size == cells * 10)
            for (i in 0 until cells) {
                val score = sqrt(cls[i].coerceIn(0f, 1f) * obj[i].coerceIn(0f, 1f))
                if (score < minScore) continue
                val r = i / cols
                val c = i % cols
                val cx = (c + box[i * 4]) * stride
                val cy = (r + box[i * 4 + 1]) * stride
                val w = exp(box[i * 4 + 2]) * stride
                val h = exp(box[i * 4 + 3]) * stride
                if (!w.isFinite() || !h.isFinite()) continue
                val points = FloatArray(10) { n ->
                    (kps[i * 10 + n] + if (n % 2 == 0) c else r) * stride
                }
                found += DetectedFace(score, cx - w / 2, cy - h / 2, w, h, points)
            }
        }
        return suppress(found)
    }

    /** [faces] best first, without those that overlap a better one by more than [NMS_OVERLAP]. */
    fun suppress(faces: List<DetectedFace>): List<DetectedFace> {
        val kept = mutableListOf<DetectedFace>()
        for (face in faces.sortedByDescending { it.score }) {
            if (kept.none { overlap(it, face) > NMS_OVERLAP }) kept += face
        }
        return kept
    }

    /** Intersection over union of the boxes of [a] and [b]. */
    fun overlap(a: DetectedFace, b: DetectedFace): Float {
        val w = min(a.left + a.width, b.left + b.width) - max(a.left, b.left)
        val h = min(a.top + a.height, b.top + b.height) - max(a.top, b.top)
        if (w <= 0f || h <= 0f) return 0f
        val inter = w * h
        return inter / (a.width * a.height + b.width * b.height - inter)
    }

    /** Whether [face], in pixels of the square, is large enough to recognize. */
    fun recognizable(face: DetectedFace): Boolean = min(face.width, face.height) >= MIN_SIDE

    /**
     * The square the detector sees for a photo of [width] x [height] whose ARGB [pixels] are
     * given, as YuNet reads it: scaled to fit (by the caller), at the top left, the rest black,
     * with red and blue swapped because the model reads BGR.
     */
    fun input(pixels: IntArray, width: Int, height: Int): IntArray {
        require(width <= SIZE && height <= SIZE && pixels.size == width * height)
        val out = IntArray(SIZE * SIZE) { 0xFF000000.toInt() }
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = pixels[y * width + x]
                out[y * SIZE + x] = (p and 0xFF00FF00.toInt()) or ((p shr 16) and 0xFF) or ((p and 0xFF) shl 16)
            }
        }
        return out
    }
}
