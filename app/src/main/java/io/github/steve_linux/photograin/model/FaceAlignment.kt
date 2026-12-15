// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * Lines a face up for SFace (the faces pack's recognizer, see docs/MODELS.md): the rotation,
 * uniform scale and shift that carry its five points as close as possible to where SFace was
 * trained to see them, in a [SIZE] square.
 */
object FaceAlignment {
    /** The side of the square SFace sees. */
    const val SIZE = 112

    /**
     * Where SFace wants the eye on the left of the picture, the other eye, the nose tip and the
     * two mouth corners (the ArcFace template, as OpenCV's FaceRecognizerSF uses it).
     */
    val TEMPLATE = floatArrayOf(
        38.2946f, 51.6963f, 73.5318f, 51.5014f, 56.0252f, 71.7366f, 41.5493f, 92.3655f, 70.7299f, 92.2041f,
    )

    /**
     * The similarity transform that best takes [points] (x0, y0, x1, y1...) to [TEMPLATE], by
     * least squares: a 2 x 3 matrix [a, -b, tx, b, a, ty] with x' = a x - b y + tx and
     * y' = b x + a y + ty. Null if the points are all in one place.
     */
    fun transform(points: FloatArray, target: FloatArray = TEMPLATE): FloatArray? {
        require(points.size == target.size && points.size % 2 == 0)
        val n = points.size / 2
        var sx = 0.0; var sy = 0.0; var dx = 0.0; var dy = 0.0
        for (i in 0 until n) {
            sx += points[2 * i]; sy += points[2 * i + 1]
            dx += target[2 * i]; dy += target[2 * i + 1]
        }
        sx /= n; sy /= n; dx /= n; dy /= n
        var variance = 0.0
        var cos = 0.0
        var sin = 0.0
        for (i in 0 until n) {
            val px = points[2 * i] - sx
            val py = points[2 * i + 1] - sy
            val qx = target[2 * i] - dx
            val qy = target[2 * i + 1] - dy
            variance += px * px + py * py
            cos += px * qx + py * qy
            sin += px * qy - py * qx
        }
        if (variance < 1e-9) return null
        val a = cos / variance
        val b = sin / variance
        val tx = dx - (a * sx - b * sy)
        val ty = dy - (b * sx + a * sy)
        return floatArrayOf(a.toFloat(), (-b).toFloat(), tx.toFloat(), b.toFloat(), a.toFloat(), ty.toFloat())
    }

    /** Where [transform] takes the point ([x], [y]). */
    fun apply(transform: FloatArray, x: Float, y: Float): Pair<Float, Float> =
        transform[0] * x + transform[1] * y + transform[2] to transform[3] * x + transform[4] * y + transform[5]
}
