// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A place on the Earth in degrees. */
data class LatLon(val lat: Double, val lon: Double)

/**
 * Web Mercator, the projection of OpenStreetMap's tiles: the whole world is the square 0..1,
 * x growing eastwards from 180°W and y southwards from about 85°N.
 */
object Mercator {
    const val MAX_LAT = 85.05112878

    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double {
        val s = sin(lat.coerceIn(-MAX_LAT, MAX_LAT) * PI / 180.0)
        return 0.5 - ln((1 + s) / (1 - s)) / (4 * PI)
    }

    fun lon(x: Double): Double = x * 360.0 - 180.0

    fun lat(y: Double): Double = atan(kotlin.math.sinh(PI * (1 - 2 * y))) * 180.0 / PI

    /** The value of the zoom-0 tile is 1: each zoom level doubles it. */
    fun worldSize(tile: Double, zoom: Double): Double = tile * Math.pow(2.0, zoom)

}

/** One map tile of the usual z/x/y scheme. */
data class TileKey(val z: Int, val x: Int, val y: Int) {
    /** The tile one level up that covers this one. */
    fun parent(): TileKey? = if (z == 0) null else TileKey(z - 1, x shr 1, y shr 1)
}

/**
 * What the map shows: [centerX] and [centerY] in Mercator units, at [zoom] where zoom 0 is the
 * whole world in one [tile] of pixels; [width] and [height] are the view's size in pixels.
 */
data class MapViewport(
    val centerX: Double,
    val centerY: Double,
    val zoom: Double,
    val width: Int,
    val height: Int,
    val tile: Double,
) {
    val worldSize: Double get() = Mercator.worldSize(tile, zoom)

    /** Where Mercator point [x], [y] falls on the screen, in pixels. */
    fun screenX(x: Double): Double = (x - centerX) * worldSize + width / 2.0
    fun screenY(y: Double): Double = (y - centerY) * worldSize + height / 2.0

    fun worldX(sx: Double): Double = centerX + (sx - width / 2.0) / worldSize
    fun worldY(sy: Double): Double = centerY + (sy - height / 2.0) / worldSize

    /** Moved by [dx], [dy] screen pixels, the way a finger drags the map. */
    fun panBy(dx: Double, dy: Double): MapViewport =
        copy(centerX = wrap(centerX - dx / worldSize), centerY = clampY(centerY - dy / worldSize, zoom))

    /** Zoomed by [factor] keeping the point under [focusX], [focusY] where it is, as a pinch does. */
    fun zoomBy(factor: Double, focusX: Double, focusY: Double, minZoom: Double = MIN_ZOOM, maxZoom: Double = MAX_ZOOM): MapViewport {
        val next = (zoom + log2(factor)).coerceIn(minZoom, maxZoom)
        val wx = worldX(focusX)
        val wy = worldY(focusY)
        val size = Mercator.worldSize(tile, next)
        return copy(
            zoom = next,
            centerX = wrap(wx - (focusX - width / 2.0) / size),
            centerY = clampY(wy - (focusY - height / 2.0) / size, next),
        )
    }

    /** The tile level to draw at this zoom: tiles show between 0.7 and 1.4 times their size. */
    fun tileZoom(maxTileZoom: Int): Int = floor(zoom + 0.5).toInt().coerceIn(0, maxTileZoom)

    /** The tiles at level [z] that cover the view; x may run past the world's edge, see [TileKey] wrapping. */
    fun visibleTiles(z: Int): List<VisibleTile> {
        val n = 1 shl z
        val x0 = floor(worldX(0.0) * n).toInt()
        val x1 = floor(worldX(width.toDouble()) * n - EDGE).toInt()
        val y0 = max(0, floor(worldY(0.0) * n).toInt())
        val y1 = min(n - 1, floor(worldY(height.toDouble()) * n - EDGE).toInt())
        val out = ArrayList<VisibleTile>()
        // Outward from the middle, so the tiles in view load first.
        val cx = (x0 + x1) / 2.0
        val cy = (y0 + y1) / 2.0
        for (ty in y0..y1) for (tx in x0..x1) {
            out += VisibleTile(TileKey(z, Math.floorMod(tx, n), ty), tx, ty)
        }
        out.sortBy { (it.column - cx) * (it.column - cx) + (it.row - cy) * (it.row - cy) }
        return out
    }

    companion object {
        const val MIN_ZOOM = 1.0
        const val MAX_ZOOM = 19.0

        /** A view ending exactly on a tile edge does not need the next tile. */
        private const val EDGE = 1e-9

        fun wrap(x: Double): Double = x - floor(x)

        /** Keeps the world's top and bottom edges from leaving the view when the map is small. */
        fun clampY(y: Double, @Suppress("UNUSED_PARAMETER") zoom: Double): Double = y.coerceIn(0.0, 1.0)

        /**
         * The view of [width] x [height] pixels that shows every point of [xs], [ys] (Mercator),
         * with [padding] pixels around them and no closer than [maxZoom], away from the insets.
         */
        fun fit(
            xs: DoubleArray,
            ys: DoubleArray,
            width: Int,
            height: Int,
            tile: Double,
            padding: Double,
            maxZoom: Double = 15.0,
            insetTop: Double = 0.0,
            insetRight: Double = 0.0,
            insetBottom: Double = 0.0,
        ): MapViewport {
            if (xs.isEmpty() || width <= 0 || height <= 0) return MapViewport(0.5, 0.5, MIN_ZOOM, width, height, tile)
            // The narrowest span in x: photos on both sides of the 180th meridian stay together.
            val sorted = xs.sortedArray()
            var gapAt = sorted.size - 1
            var gap = sorted[0] + 1 - sorted[sorted.size - 1]
            for (i in 0 until sorted.size - 1) {
                val g = sorted[i + 1] - sorted[i]
                if (g > gap) {
                    gap = g
                    gapAt = i
                }
            }
            val minX = sorted[(gapAt + 1) % sorted.size]
            val spanX = 1 - gap
            val minY = ys.min()
            val maxY = ys.max()
            val spanY = maxY - minY
            // Buttons and panels over the map cover [insetTop], [insetRight] and [insetBottom] pixels.
            val availW = max(1.0, width - insetRight - 2 * padding)
            val availH = max(1.0, height - insetTop - insetBottom - 2 * padding)
            val zx = if (spanX <= 0) maxZoom else log2(availW / (spanX * tile))
            val zy = if (spanY <= 0) maxZoom else log2(availH / (spanY * tile))
            val zoom = min(min(zx, zy), maxZoom).coerceIn(MIN_ZOOM, MAX_ZOOM)
            val size = Mercator.worldSize(tile, zoom)
            // The photos sit in the middle of the free part of the view, not of the whole view.
            val shiftX = (-insetRight / 2) / size
            val shiftY = ((insetTop - insetBottom) / 2) / size
            return MapViewport(wrap(minX + spanX / 2 - shiftX), (minY + maxY) / 2 - shiftY, zoom, width, height, tile)
        }
    }
}

/** A tile in view: [key] is the tile to load, [column] and [row] where it goes (column may be outside 0..2^z). */
data class VisibleTile(val key: TileKey, val column: Int, val row: Int)
