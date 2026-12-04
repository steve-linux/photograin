// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.abs

/**
 * How a live frame (camera or video) is turned upright before it enters the pipeline.
 *
 * Positions are normalized: the output with its top row first (as Photograin's offscreen
 * buffers hold images), the input texture as GL samples it (bottom row first), before the
 * stream's own transform (SurfaceTexture.getTransformMatrix) is applied.
 */
object LiveOrientation {
    /**
     * The affine map (a, b, c, d, e, f) from an output position (x, y) to a texture position
     * (a*x + b*y + c, d*x + e*y + f): the output is the input rotated by [rotation] degrees
     * clockwise and then, with [mirror], flipped left to right.
     */
    fun outputToTexture(rotation: Int, mirror: Boolean): FloatArray {
        // Output -> upright image (top row first), undoing the mirror first.
        val mx = if (mirror) -1f else 1f
        val mc = if (mirror) 1f else 0f
        // Upright image -> source image (top row first): the inverse of a clockwise rotation.
        val r = when (normalize(rotation)) {
            90 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f)
            180 -> floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f)
            270 -> floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f)
            else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        }
        // Compose: source(x, y) = r(mx * x + mc, y).
        val a = r[0] * mx
        val b = r[1]
        val c = r[0] * mc + r[2]
        val d = r[3] * mx
        val e = r[4]
        val f = r[3] * mc + r[5]
        // Source top-row-first -> GL texture (bottom row first): v = 1 - y.
        return floatArrayOf(a, b, c, -d, -e, 1f - f)
    }

    /** The same map as a GLSL mat3 (column-major), for glUniformMatrix3fv. */
    fun toGlMat3(m: FloatArray): FloatArray = floatArrayOf(
        m[0], m[3], 0f,
        m[1], m[4], 0f,
        m[2], m[5], 1f,
    )

    /**
     * The upright size of a frame: [width] x [height] as the stream delivers it, swapped when
     * the stream's own transform ([streamMatrix], a column-major 4x4) turns it a quarter, and
     * again when [rotation] does.
     */
    fun uprightSize(width: Int, height: Int, streamMatrix: FloatArray?, rotation: Int): PxSize {
        var swap = streamMatrix != null &&
            abs(streamMatrix[0]) + abs(streamMatrix[5]) < abs(streamMatrix[1]) + abs(streamMatrix[4])
        if (normalize(rotation) % 180 == 90) swap = !swap
        return if (swap) PxSize(height, width) else PxSize(width, height)
    }

    fun normalize(rotation: Int): Int = ((rotation % 360) + 360) % 360 / 90 * 90
}
