// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.math.Vec2
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A line drawn on the photo that should end up upright or level, normalized (0..1) to the rotated
 * frame before perspective and straightening, like [Quad]. Steeper than 45° it is a vertical.
 */
@Serializable
data class Guide(val x0: Float, val y0: Float, val x1: Float, val y1: Float) {
    /** Whether it is a vertical in a frame of the given proportions. */
    fun isVertical(frameWidth: Double, frameHeight: Double): Boolean =
        abs((y1 - y0) * frameHeight) > abs((x1 - x0) * frameWidth)

    fun withEnd(end: Int, x: Float, y: Float): Guide {
        val cx = x.coerceIn(0f, 1f)
        val cy = y.coerceIn(0f, 1f)
        return if (end == 0) copy(x0 = cx, y0 = cy) else copy(x1 = cx, y1 = cy)
    }

    fun rotatedClockwise() = Guide(1f - y0, x0, 1f - y1, x1)

    fun flippedHorizontally() = Guide(1f - x0, y0, 1f - x1, y1)

    fun flippedVertically() = Guide(x0, 1f - y0, x1, 1f - y1)
}

/**
 * Guided Upright: from up to four lines drawn by hand, the perspective that makes the verticals
 * upright and the horizontals level, as Lightroom's Guided Upright does.
 *
 * Two or more verticals meet at a vanishing point; one alone gives just its direction. The same
 * for horizontals. With lines of one kind only, the other kind is taken square to them, so the
 * photo is levelled with them rather than sheared. A quadrilateral with its sides through the two
 * vanishing points, around the middle of the frame, is then taken to a rectangle, exactly like the
 * four-point perspective.
 */
object GuidedUpright {
    const val MAX_GUIDES = 4

    /**
     * How close to the middle a vanishing point may be, in half diagonals of the frame. Closer,
     * the lines converge so much that straightening them would stretch the photo beyond use.
     */
    const val MIN_VANISHING_DISTANCE = 1.1

    /** Shortest guide that counts, as a fraction of the half diagonal. */
    private const val MIN_LENGTH = 0.02

    /**
     * The correction in frame pixels (oriented frame -> corrected frame), or null when the lines
     * give none: no usable line, or lines that converge too much or cross the photo.
     */
    fun correction(guides: List<Guide>, frameWidth: Double, frameHeight: Double): Homography? {
        if (guides.isEmpty()) return null
        val cx = frameWidth / 2
        val cy = frameHeight / 2
        val half = hypot(frameWidth, frameHeight) / 2
        // Centred, in half diagonals, so the arithmetic stays well conditioned.
        fun unit(x: Float, y: Float) = Vec2((x * frameWidth - cx) / half, (y * frameHeight - cy) / half)
        val verticals = ArrayList<Pair<Vec2, Vec2>>()
        val horizontals = ArrayList<Pair<Vec2, Vec2>>()
        for (g in guides.take(MAX_GUIDES)) {
            val a = unit(g.x0, g.y0)
            val b = unit(g.x1, g.y1)
            if (hypot(b.x - a.x, b.y - a.y) < MIN_LENGTH) continue
            if (g.isVertical(frameWidth, frameHeight)) verticals += a to b else horizontals += a to b
        }
        if (verticals.isEmpty() && horizontals.isEmpty()) return null

        val foundV = vanishingPoint(verticals)
        val foundH = vanishingPoint(horizontals)
        for (v in listOfNotNull(foundV, foundH)) if (tooClose(v)) return null
        val origin = Vec2(0.0, 0.0)
        val vv = foundV ?: run {
            val dh = direction(foundH!!, origin, vertical = false)
            doubleArrayOf(-dh.y, dh.x, 0.0)
        }
        val vh = foundH ?: run {
            val dv = direction(vv, origin, vertical = true)
            doubleArrayOf(dv.y, -dv.x, 0.0)
        }
        val dv = direction(vv, origin, vertical = true)
        val dh = direction(vh, origin, vertical = false)

        val s = 0.5
        fun through(p: Vec2, vp: DoubleArray) = cross(doubleArrayOf(p.x, p.y, 1.0), vp)
        val left = through(Vec2(-s * dh.x, -s * dh.y), vv)
        val right = through(Vec2(s * dh.x, s * dh.y), vv)
        val top = through(Vec2(-s * dv.x, -s * dv.y), vh)
        val bottom = through(Vec2(s * dv.x, s * dv.y), vh)
        val corners = listOf(left to top, right to top, right to bottom, left to bottom).map { (a, b) ->
            val p = cross(a, b)
            if (abs(p[2]) < 1e-9) return null
            Vec2(cx + p[0] / p[2] * half, cy + p[1] / p[2] * half)
        }
        if (!isClockwiseConvex(corners)) return null
        return rectangleFor(corners)
    }

    /**
     * Takes four corners (top left, top right, bottom right, bottom left) to a rectangle of their
     * average width and height around their middle, so what they mark keeps its place and size.
     */
    fun rectangleFor(p: List<Vec2>): Homography? {
        fun dist(a: Vec2, b: Vec2) = hypot(a.x - b.x, a.y - b.y)
        val w = (dist(p[0], p[1]) + dist(p[3], p[2])) / 2
        val h = (dist(p[0], p[3]) + dist(p[1], p[2])) / 2
        val cx = p.sumOf { it.x } / 4
        val cy = p.sumOf { it.y } / 4
        val rect = listOf(
            Vec2(cx - w / 2, cy - h / 2), Vec2(cx + w / 2, cy - h / 2),
            Vec2(cx + w / 2, cy + h / 2), Vec2(cx - w / 2, cy + h / 2),
        )
        return Homography.fromPoints(p, rect)
    }

    /** Clockwise on screen (y down) and convex: the only shape with a sensible rectangle to become. */
    private fun isClockwiseConvex(p: List<Vec2>): Boolean {
        for (k in 0 until 4) {
            val a = p[k]
            val b = p[(k + 1) % 4]
            val c = p[(k + 2) % 4]
            if ((b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) <= 0) return false
        }
        return true
    }

    private fun tooClose(v: DoubleArray): Boolean {
        val norm = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (abs(v[2]) < 1e-9 * norm) return false
        return hypot(v[0] / v[2], v[1] / v[2]) < MIN_VANISHING_DISTANCE
    }

    /**
     * Where the lines meet, in homogeneous coordinates (third value 0 for parallel lines): for one
     * line its direction, for more the point closest to all of them in the least squares sense.
     */
    private fun vanishingPoint(lines: List<Pair<Vec2, Vec2>>): DoubleArray? {
        if (lines.isEmpty()) return null
        if (lines.size == 1) {
            val (a, b) = lines[0]
            return doubleArrayOf(b.x - a.x, b.y - a.y, 0.0)
        }
        val m = Array(3) { DoubleArray(3) }
        for ((a, b) in lines) {
            val l = cross(doubleArrayOf(a.x, a.y, 1.0), doubleArrayOf(b.x, b.y, 1.0))
            val n = hypot(l[0], l[1])
            for (i in 0 until 3) for (j in 0 until 3) m[i][j] += l[i] * l[j] / (n * n)
        }
        return smallestEigenvector(m)
    }

    /** Unit direction from [p] toward the vanishing point [v]: down for verticals, right for horizontals. */
    private fun direction(v: DoubleArray, p: Vec2, vertical: Boolean): Vec2 {
        val norm = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        var dx: Double
        var dy: Double
        if (abs(v[2]) < 1e-9 * norm) {
            dx = v[0]; dy = v[1]
        } else {
            dx = v[0] / v[2] - p.x; dy = v[1] / v[2] - p.y
        }
        val len = hypot(dx, dy)
        dx /= len; dy /= len
        if ((vertical && dy < 0) || (!vertical && dx < 0)) {
            dx = -dx; dy = -dy
        }
        return Vec2(dx, dy)
    }

    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(
        a[1] * b[2] - a[2] * b[1],
        a[2] * b[0] - a[0] * b[2],
        a[0] * b[1] - a[1] * b[0],
    )

    /** Eigenvector of the smallest eigenvalue of a symmetric 3x3 matrix, by Jacobi rotations. */
    private fun smallestEigenvector(input: Array<DoubleArray>): DoubleArray {
        val a = Array(3) { input[it].clone() }
        val v = Array(3) { i -> DoubleArray(3) { j -> if (i == j) 1.0 else 0.0 } }
        repeat(50) {
            var p = 0
            var q = 1
            for ((i, j) in listOf(0 to 2, 1 to 2)) if (abs(a[i][j]) > abs(a[p][q])) { p = i; q = j }
            if (abs(a[p][q]) < 1e-15) return@repeat
            val theta = (a[q][q] - a[p][p]) / (2 * a[p][q])
            val t = (if (theta >= 0) 1.0 else -1.0) / (abs(theta) + sqrt(theta * theta + 1))
            val c = 1 / sqrt(t * t + 1)
            val s = t * c
            for (k in 0 until 3) {
                val akp = a[k][p]
                val akq = a[k][q]
                a[k][p] = c * akp - s * akq
                a[k][q] = s * akp + c * akq
            }
            for (k in 0 until 3) {
                val apk = a[p][k]
                val aqk = a[q][k]
                a[p][k] = c * apk - s * aqk
                a[q][k] = s * apk + c * aqk
            }
            for (k in 0 until 3) {
                val vkp = v[k][p]
                val vkq = v[k][q]
                v[k][p] = c * vkp - s * vkq
                v[k][q] = s * vkp + c * vkq
            }
        }
        val smallest = (0 until 3).minBy { a[it][it] }
        return DoubleArray(3) { v[it][smallest] }
    }
}
