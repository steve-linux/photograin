// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.io.BufferedReader

/**
 * The offline world map of the Map tab, read from the text file that tools/basemap/build_basemap.py
 * makes from Natural Earth (public domain): land, lakes and borders at two levels of detail, and
 * places to name. Coordinates are Mercator (see [Mercator]) scaled to 0..[SCALE].
 */
class Basemap(
    /** Index 0 is the whole-world detail (1:110m), 1 the closer one (1:50m). */
    val land: List<List<MapShape>>,
    val lakes: List<List<MapShape>>,
    val borders: List<List<MapShape>>,
    /** Places, most important first. */
    val places: List<MapPlace>,
) {
    /** The detail to draw at map zoom [zoom]: the coarse one shows the whole world quicker. */
    fun detailFor(zoom: Double): Int = if (zoom < 3.5) 0 else 1

    /** The place nearest to Mercator [x], [y] no further than [maxDistance] (Mercator units), if any. */
    fun nearestPlace(x: Double, y: Double, maxDistance: Double): MapPlace? {
        var best: MapPlace? = null
        var bestD = maxDistance * maxDistance
        for (p in places) {
            var dx = p.x - x
            if (dx > 0.5) dx -= 1.0 else if (dx < -0.5) dx += 1.0
            val dy = p.y - y
            val d = dx * dx + dy * dy
            if (d < bestD) {
                bestD = d
                best = p
            }
        }
        return best
    }

    companion object {
        const val SCALE = 1 shl 20

        /** Reads the format described in tools/basemap/build_basemap.py. */
        fun read(reader: BufferedReader): Basemap {
            val land = listOf(ArrayList<MapShape>(), ArrayList())
            val lakes = listOf(ArrayList<MapShape>(), ArrayList())
            val borders = listOf(ArrayList<MapShape>(), ArrayList())
            val places = ArrayList<MapPlace>()
            val header = reader.readLine()
            require(header != null && header.startsWith("PGMAP 1")) { "Not a Photograin basemap" }
            var target: MutableList<MapShape>? = null
            var ringsLeft = 0
            var rings = ArrayList<FloatArray>()
            var closed = true
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty() || line[0] == '#') continue
                if (ringsLeft > 0) {
                    rings += parseRing(line)
                    if (--ringsLeft == 0) target?.add(MapShape(rings, closed))
                    continue
                }
                when (line[0]) {
                    'G' -> {
                        val parts = line.split(' ')
                        val detail = parts[2].toInt().coerceIn(0, 1)
                        target = when (parts[1]) {
                            "L" -> land[detail]
                            "W" -> lakes[detail]
                            "B" -> borders[detail]
                            else -> null
                        }
                    }
                    'P' -> {
                        ringsLeft = line.substring(2).trim().toInt()
                        rings = ArrayList(ringsLeft)
                        closed = true
                    }
                    'S' -> {
                        ringsLeft = 1
                        rings = ArrayList(1)
                        closed = false
                    }
                    'C' -> {
                        val parts = line.split(' ', limit = 5)
                        if (parts.size == 5) {
                            places += MapPlace(
                                name = parts[4],
                                minZoom = parts[1].toInt() / 10f,
                                x = parts[2].toDouble() / SCALE,
                                y = parts[3].toDouble() / SCALE,
                            )
                        }
                    }
                }
            }
            return Basemap(land, lakes, borders, places)
        }

        /** "n x y dx dy …" as n points x0, y0, x1, y1… in Mercator units (0..1). */
        internal fun parseRing(line: String): FloatArray {
            var pos = 0
            fun next(): Int {
                while (line[pos] == ' ') pos++
                var negative = false
                if (line[pos] == '-') {
                    negative = true
                    pos++
                }
                var v = 0
                while (pos < line.length && line[pos] != ' ') {
                    v = v * 10 + (line[pos] - '0')
                    pos++
                }
                return if (negative) -v else v
            }
            val n = next()
            val out = FloatArray(n * 2)
            var x = 0
            var y = 0
            for (i in 0 until n) {
                if (i == 0) {
                    x = next(); y = next()
                } else {
                    x += next(); y += next()
                }
                out[2 * i] = x.toFloat() / SCALE
                out[2 * i + 1] = y.toFloat() / SCALE
            }
            return out
        }
    }
}

/**
 * A polygon with holes ([closed]) or a line: each ring is x0, y0, x1, y1… in Mercator units.
 * [minX]…[maxY] bound it, so tiles skip the shapes they do not touch.
 */
class MapShape(val rings: List<FloatArray>, val closed: Boolean) {
    val minX: Float
    val minY: Float
    val maxX: Float
    val maxY: Float

    init {
        var a = Float.MAX_VALUE
        var b = Float.MAX_VALUE
        var c = -Float.MAX_VALUE
        var d = -Float.MAX_VALUE
        for (r in rings) {
            var i = 0
            while (i < r.size) {
                if (r[i] < a) a = r[i]
                if (r[i] > c) c = r[i]
                if (r[i + 1] < b) b = r[i + 1]
                if (r[i + 1] > d) d = r[i + 1]
                i += 2
            }
        }
        minX = a; minY = b; maxX = c; maxY = d
    }

    fun intersects(x0: Float, y0: Float, x1: Float, y1: Float): Boolean =
        maxX >= x0 && minX <= x1 && maxY >= y0 && minY <= y1
}

/** A city or town to name on the map from zoom [minZoom], at Mercator [x], [y]. */
data class MapPlace(val name: String, val minZoom: Float, val x: Double, val y: Double)
