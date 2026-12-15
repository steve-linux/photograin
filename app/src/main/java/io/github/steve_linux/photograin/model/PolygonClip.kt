// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

/**
 * Cuts a closed ring (x0, y0, x1, y1…) to the rectangle [left]..[right] x [top]..[bottom]
 * (Sutherland–Hodgman), so a tile draws only the part of a coastline it shows and never meets
 * the huge coordinates a continent has at street zoom. Returns the cut ring, empty if nothing is left.
 */
object PolygonClip {
    fun clip(ring: FloatArray, left: Float, top: Float, right: Float, bottom: Float): FloatArray {
        var pts = ring
        for (edge in 0 until 4) {
            if (pts.size < 6) return FloatArray(0)
            pts = clipEdge(pts, edge, left, top, right, bottom)
        }
        return if (pts.size < 6) FloatArray(0) else pts
    }

    private fun inside(x: Float, y: Float, edge: Int, l: Float, t: Float, r: Float, b: Float) = when (edge) {
        0 -> x >= l
        1 -> x <= r
        2 -> y >= t
        else -> y <= b
    }

    private fun clipEdge(pts: FloatArray, edge: Int, l: Float, t: Float, r: Float, b: Float): FloatArray {
        val out = FloatList(pts.size + 8)
        val n = pts.size / 2
        var px = pts[2 * (n - 1)]
        var py = pts[2 * (n - 1) + 1]
        var pIn = inside(px, py, edge, l, t, r, b)
        for (i in 0 until n) {
            val cx = pts[2 * i]
            val cy = pts[2 * i + 1]
            val cIn = inside(cx, cy, edge, l, t, r, b)
            if (cIn != pIn) {
                // Where the segment crosses the edge.
                val (ix, iy) = when (edge) {
                    0, 1 -> {
                        val ex = if (edge == 0) l else r
                        val k = (ex - px) / (cx - px)
                        ex to py + k * (cy - py)
                    }
                    else -> {
                        val ey = if (edge == 2) t else b
                        val k = (ey - py) / (cy - py)
                        px + k * (cx - px) to ey
                    }
                }
                out.add(ix); out.add(iy)
            }
            if (cIn) {
                out.add(cx); out.add(cy)
            }
            px = cx; py = cy; pIn = cIn
        }
        return out.toArray()
    }

    private class FloatList(capacity: Int) {
        private var data = FloatArray(capacity)
        private var size = 0
        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2 + 4)
            data[size++] = v
        }
        fun toArray(): FloatArray = data.copyOf(size)
    }
}
