// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Basemap
import io.github.steve_linux.photograin.model.MapViewport
import io.github.steve_linux.photograin.model.Mercator
import io.github.steve_linux.photograin.model.PhotoClusters
import io.github.steve_linux.photograin.model.PlacedPhoto
import io.github.steve_linux.photograin.model.PolygonClip
import io.github.steve_linux.photograin.model.TileKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.StringReader

class MapTest {
    @Test
    fun mercatorRoundTrips() {
        for ((lat, lon) in listOf(0.0 to 0.0, 41.9 to 12.5, -33.9 to 151.2, 64.1 to -21.9)) {
            assertEquals(lat, Mercator.lat(Mercator.y(lat)), 1e-9)
            assertEquals(lon, Mercator.lon(Mercator.x(lon)), 1e-9)
        }
        assertEquals(0.5, Mercator.y(0.0), 1e-12)
        assertTrue(Mercator.y(60.0) < 0.5)
    }

    @Test
    fun pinchKeepsTheFocusInPlace() {
        val vp = MapViewport(0.53, 0.37, 5.0, 1080, 2000, 700.0)
        val wx = vp.worldX(300.0)
        val wy = vp.worldY(1500.0)
        val zoomed = vp.zoomBy(2.0, 300.0, 1500.0)
        assertEquals(6.0, zoomed.zoom, 1e-9)
        assertEquals(wx, zoomed.worldX(300.0), 1e-12)
        assertEquals(wy, zoomed.worldY(1500.0), 1e-12)
    }

    @Test
    fun panWrapsAroundTheWorld() {
        val vp = MapViewport(0.01, 0.5, 1.0, 1000, 1000, 500.0)
        val moved = vp.panBy(100.0, 0.0)
        assertTrue(moved.centerX in 0.9..1.0)
    }

    @Test
    fun fitFramesPhotosAcrossTheDateLine() {
        val xs = doubleArrayOf(Mercator.x(179.0), Mercator.x(-179.0))
        val ys = doubleArrayOf(Mercator.y(-17.0), Mercator.y(-18.0))
        val vp = MapViewport.fit(xs, ys, 1000, 1000, 500.0, 50.0)
        // The middle is on the 180th meridian, not on the other side of the world.
        val lon = Mercator.lon(vp.centerX)
        assertTrue("$lon", lon > 179.0 || lon < -179.0)
        assertTrue(vp.zoom > 5)
    }

    @Test
    fun fitKeepsPhotosClearOfButtonsAndPanel() {
        val xs = doubleArrayOf(Mercator.x(9.19), Mercator.x(12.49), Mercator.x(13.36))
        val ys = doubleArrayOf(Mercator.y(45.46), Mercator.y(41.89), Mercator.y(38.12))
        val vp = MapViewport.fit(xs, ys, 1080, 2000, 700.0, 160.0, insetTop = 180.0, insetRight = 200.0, insetBottom = 470.0)
        for (i in xs.indices) {
            assertTrue(vp.screenX(xs[i]) in 160.0..(1080.0 - 200 - 159))
            assertTrue(vp.screenY(ys[i]) in (180.0 + 159)..(2000.0 - 470 - 159))
        }
    }

    @Test
    fun visibleTilesCoverTheView() {
        val vp = MapViewport(0.5, 0.5, 2.0, 1024, 1024, 256.0)
        val tiles = vp.visibleTiles(2)
        assertEquals(16, tiles.size)
        assertTrue(tiles.all { it.key.x in 0..3 && it.key.y in 0..3 })
        assertEquals(TileKey(1, 1, 0), TileKey(2, 3, 1).parent())
    }

    @Test
    fun nearPhotosShareAMarker() {
        val rome = PlacedPhoto("a", Mercator.x(12.49), Mercator.y(41.89), 1)
        val rome2 = PlacedPhoto("b", Mercator.x(12.50), Mercator.y(41.90), 2)
        val milan = PlacedPhoto("c", Mercator.x(9.19), Mercator.y(45.46), 3)
        val world = 256.0 * Math.pow(2.0, 5.0)
        val groups = PhotoClusters.cluster(listOf(rome, rome2, milan), world, 60.0)
        assertEquals(2, groups.size)
        val big = groups.first { it.size == 2 }
        assertEquals("b", big.cover.uri)
        // Far enough in, every photo has its own marker.
        assertEquals(3, PhotoClusters.cluster(listOf(rome, rome2, milan), 256.0 * Math.pow(2.0, 16.0), 60.0).size)
        // Whole world: one marker.
        assertEquals(1, PhotoClusters.cluster(listOf(rome, rome2, milan), 256.0, 60.0).size)
    }

    @Test
    fun markersJoinAcrossTheDateLine() {
        val a = PlacedPhoto("a", Mercator.x(179.99), 0.5, 1)
        val b = PlacedPhoto("b", Mercator.x(-179.99), 0.5, 2)
        val groups = PhotoClusters.cluster(listOf(a, b), 256.0 * 64, 60.0)
        assertEquals(1, groups.size)
        assertTrue(groups[0].x < 0.001 || groups[0].x > 0.999)
    }

    @Test
    fun clipKeepsTheInsidePart() {
        val square = floatArrayOf(-1f, -1f, 2f, -1f, 2f, 2f, -1f, 2f)
        val cut = PolygonClip.clip(square, 0f, 0f, 1f, 1f)
        assertEquals(8, cut.size)
        assertTrue(cut.all { it in 0f..1f })
        val outside = floatArrayOf(5f, 5f, 6f, 5f, 6f, 6f)
        assertEquals(0, PolygonClip.clip(outside, 0f, 0f, 1f, 1f).size)
    }

    @Test
    fun readsTheBasemapFormat() {
        val text = """
            PGMAP 1
            # test
            G L 0
            P 2
            3 0 0 1024 0 0 1024
            3 10 10 5 0 0 5
            G B 1
            S
            2 100 100 -50 25
            C 31 524288 524288 Null Island
        """.trimIndent()
        val map = Basemap.read(BufferedReader(StringReader(text)))
        assertEquals(1, map.land[0].size)
        assertEquals(2, map.land[0][0].rings.size)
        assertEquals(1024f / Basemap.SCALE, map.land[0][0].rings[0][2], 1e-9f)
        assertEquals(1, map.borders[1].size)
        assertEquals(50f / Basemap.SCALE, map.borders[1][0].rings[0][2], 1e-9f)
        assertEquals(125f / Basemap.SCALE, map.borders[1][0].rings[0][3], 1e-9f)
        assertEquals("Null Island", map.places.single().name)
        assertEquals(3.1f, map.places.single().minZoom, 1e-6f)
        assertEquals("Null Island", map.nearestPlace(0.5, 0.5001, 0.001)?.name)
    }

    @Test
    fun theBundledWorldMapReads() {
        val file = listOf("src/main/assets/basemap/world.pgmap", "app/src/main/assets/basemap/world.pgmap").map { java.io.File(it) }.first { it.exists() }
        val map = file.bufferedReader().use(Basemap::read)
        assertTrue(map.land[0].size > 100)
        assertTrue(map.land[1].size > 1000)
        assertTrue(map.places.size > 5000)
        val x = Mercator.x(12.4964)
        val y = Mercator.y(41.9028)
        assertEquals("Rome", map.nearestPlace(x, y, 0.001)?.name)
    }
}
