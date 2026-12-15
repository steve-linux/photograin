// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** A photo with a position: [x] and [y] in Mercator units (see [Mercator]), [takenMillis] to pick the newest. */
data class PlacedPhoto(val uri: String, val x: Double, val y: Double, val takenMillis: Long)

/**
 * Photos close to each other on the map at one zoom level, drawn as one marker: [x], [y] are the
 * middle of [photos] (Mercator), and [cover] is the newest of them, the one the marker shows.
 */
data class PhotoCluster(val x: Double, val y: Double, val photos: List<PlacedPhoto>) {
    val cover: PlacedPhoto get() = photos.maxBy { it.takenMillis }
    val size: Int get() = photos.size

    /** The Mercator box around the photos, for zooming in on them. */
    fun bounds(): DoubleArray {
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        for (p in photos) {
            minX = min(minX, p.x); maxX = max(maxX, p.x)
            minY = min(minY, p.y); maxY = max(maxY, p.y)
        }
        return doubleArrayOf(minX, minY, maxX, maxY)
    }
}

object PhotoClusters {
    /**
     * Groups [photos] so that no two markers are closer than [radius] pixels on a map of
     * [worldSize] pixels (the whole world's width at the zoom shown), as photo maps do.
     *
     * Greedy and in one pass: photos are put in a grid of [radius]-sized cells; each photo not
     * taken yet starts a group and takes the free photos within [radius] of it from its own and
     * neighbouring cells. Photos are visited newest first, so markers sit where recent photos
     * are, and the same input gives the same groups whatever the pan.
     */
    fun cluster(photos: List<PlacedPhoto>, worldSize: Double, radius: Double): List<PhotoCluster> {
        if (photos.isEmpty()) return emptyList()
        val cell = radius / worldSize
        val order = photos.sortedWith(compareByDescending<PlacedPhoto> { it.takenMillis }.thenBy { it.uri })
        val columns = max(1, kotlin.math.ceil(1.0 / cell).toInt())
        val grid = HashMap<Long, MutableList<Int>>()
        fun keyOf(cx: Int, cy: Int) = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)
        val cellX = IntArray(order.size)
        val cellY = IntArray(order.size)
        order.forEachIndexed { i, p ->
            cellX[i] = Math.floorMod(floor(p.x / cell).toInt(), columns)
            cellY[i] = floor(p.y / cell).toInt()
            grid.getOrPut(keyOf(cellX[i], cellY[i])) { ArrayList() } += i
        }
        val taken = BooleanArray(order.size)
        val r2 = cell * cell
        val out = ArrayList<PhotoCluster>()
        for (i in order.indices) {
            if (taken[i]) continue
            taken[i] = true
            val seed = order[i]
            val members = arrayListOf(seed)
            var sumX = seed.x
            var sumY = seed.y
            for (dy in -1..1) for (dx in -1..1) {
                // Cells wrap around the 180th meridian like the map does.
                val cx = Math.floorMod(cellX[i] + dx, columns)
                for (j in grid[keyOf(cx, cellY[i] + dy)].orEmpty()) {
                    if (taken[j]) continue
                    val p = order[j]
                    var ddx = p.x - seed.x
                    if (ddx > 0.5) ddx -= 1.0 else if (ddx < -0.5) ddx += 1.0
                    val ddy = p.y - seed.y
                    if (ddx * ddx + ddy * ddy <= r2) {
                        taken[j] = true
                        members += p
                        // Kept on the seed's side of the meridian, so the middle is right.
                        sumX += seed.x + ddx
                        sumY += p.y
                    }
                }
            }
            val x = sumX / members.size
            out += PhotoCluster(x - floor(x), sumY / members.size, members)
        }
        return out
    }
}
