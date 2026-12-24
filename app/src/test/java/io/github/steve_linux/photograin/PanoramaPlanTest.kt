// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.PanoAlignment
import io.github.steve_linux.photograin.model.PanoFrame
import io.github.steve_linux.photograin.model.PanoLayout
import io.github.steve_linux.photograin.model.PanoProblem
import io.github.steve_linux.photograin.model.PanoProjection
import io.github.steve_linux.photograin.model.PanoramaPlan
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.GregorianCalendar

class PanoramaPlanTest {
    private val shot = PanoFrame(4000, 3000, raw = false, focal35 = 26.0)

    @Test
    fun needsTwoToThirtySameShapedShots() {
        assertEquals(PanoProblem.TOO_FEW, PanoramaPlan.problem(listOf(shot)))
        assertNull(PanoramaPlan.problem(listOf(shot, shot)))
        assertNull(PanoramaPlan.problem(List(30) { shot }))
        assertEquals(PanoProblem.TOO_MANY, PanoramaPlan.problem(List(31) { shot }))
        assertEquals(PanoProblem.DIFFERENT_SHAPES, PanoramaPlan.problem(listOf(shot, PanoFrame(3000, 4000, raw = false))))
    }

    @Test
    fun focalLengthFromThe35mmEquivalent() {
        // A phone's 26 mm main camera on a 4:3 sensor: about 0.75 of the width, a 67 degree view.
        assertEquals(0.751, PanoramaPlan.focalHint(shot), 0.002)
        // The same lens in portrait sees less across: relative to the narrower width it is longer.
        assertEquals(1.002, PanoramaPlan.focalHint(PanoFrame(3000, 4000, raw = false, focal35 = 26.0)), 0.002)
        // 3:2 full frame at 36 mm: exactly the width.
        assertEquals(1.0, PanoramaPlan.focalHint(PanoFrame(6000, 4000, raw = true, focal35 = 36.0)), 0.001)
        assertEquals(0.0, PanoramaPlan.focalHint(PanoFrame(6000, 4000, raw = false)), 0.0)
    }

    @Test
    fun alignsAndPreviewsSmall() {
        assertEquals(1280 to 960, PanoramaPlan.alignSize(shot))
        assertEquals(800 to 600, PanoramaPlan.alignSize(PanoFrame(800, 600, raw = false)))
        assertEquals(640 to 480, PanoramaPlan.previewSize(1280, 960))
        assertEquals(400 to 300, PanoramaPlan.previewSize(400, 300))
    }

    @Test
    fun scalesDownOnlyWhenNeeded() {
        val pano = 60_000_000L
        val frame = 12_000_000L
        val full = PanoramaPlan.bytesNeeded(pano, frame, raw = false)
        assertEquals(1f, PanoramaPlan.scaleFor(pano, frame, false, full), 0f)
        val half = PanoramaPlan.scaleFor(pano, frame, false, full / 4)
        assertTrue(half in 0.45f..0.5f)
        assertTrue(PanoramaPlan.bytesNeeded(pano, frame, false) * half * half <= full / 4)
        // RAW shots are decoded to half floats: more memory.
        assertTrue(PanoramaPlan.bytesNeeded(pano, frame, raw = true) > full)
        // Past 100 MP the panorama is scaled down whatever the memory.
        val huge = PanoramaPlan.scaleFor(400_000_000L, frame, false, Long.MAX_VALUE)
        assertEquals(0.5f, huge, 0.001f)
        assertEquals(0.125f, PanoramaPlan.scaleFor(pano, frame, false, 1_000L), 0f)
    }

    @Test
    fun readsTheNativeAlignment() {
        val camera = { used: Boolean -> doubleArrayOf(if (used) 1.0 else 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 1.0) }
        val packed = doubleArrayOf(0.75, 1.0, 2.0, 0.4, 3.0) + camera(true) + camera(true) + camera(false)
        val a = PanoAlignment.fromNative(packed)
        assertEquals(0.75, a.focal, 0.0)
        assertEquals(1, a.reference)
        assertEquals(2, a.pairs)
        assertEquals(listOf(true, true, false), a.used)
        assertEquals(2, a.usedCount)
        assertEquals(listOf(2), a.leftOut)
        assertTrue(a.stitchable)
        assertArrayEquals(packed, a.packed, 0.0)
        // Gains measured on gamma-encoded pixels become gains on linear light; the rest stays.
        val brighter = PanoAlignment.fromNative(packed.copyOf().also { it[5 + 10] = 2.0 })
        val linear = brighter.linearPacked()
        assertEquals(Math.pow(2.0, 2.2), linear[5 + 10], 1e-9)
        assertEquals(1.0, linear[5 + 11], 0.0)
        assertEquals(0.75, linear[0], 0.0)
        val alone = PanoAlignment.fromNative(doubleArrayOf(0.75, 0.0, 0.0, 0.0, 2.0) + camera(false) + camera(true))
        assertFalse(alone.stitchable)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsMalformedAlignment() {
        PanoAlignment.fromNative(doubleArrayOf(0.75, 0.0, 0.0, 0.0, 2.0, 1.0))
    }

    @Test
    fun layoutTravelsBothWays() {
        val layout = PanoLayout(PanoProjection.CYLINDRICAL, 4000, 3000, -6000, -1400, 12000, 2800, tooWide = false, cropped = true)
        assertEquals(layout, PanoLayout.fromNative(layout.toNative()))
        assertEquals(33_600_000L, layout.pixels)
    }

    @Test
    fun picksAProjection() {
        fun layout(p: PanoProjection, w: Int, h: Int, tooWide: Boolean = false) =
            PanoLayout(p, 4000, 3000, 0, 0, w, h, tooWide, cropped = false)
        // Three shots of a building: perspective barely stretches.
        val narrow = mapOf(
            PanoProjection.SPHERICAL to layout(PanoProjection.SPHERICAL, 8000, 3200),
            PanoProjection.CYLINDRICAL to layout(PanoProjection.CYLINDRICAL, 8000, 3300),
            PanoProjection.PERSPECTIVE to layout(PanoProjection.PERSPECTIVE, 11000, 3600),
        )
        assertEquals(PanoProjection.PERSPECTIVE, PanoramaPlan.autoProjection(narrow, 3000))
        // A row of shots too wide for perspective: cylindrical.
        val row = mapOf(
            PanoProjection.SPHERICAL to layout(PanoProjection.SPHERICAL, 20000, 3400),
            PanoProjection.CYLINDRICAL to layout(PanoProjection.CYLINDRICAL, 20000, 3500),
            PanoProjection.PERSPECTIVE to layout(PanoProjection.PERSPECTIVE, 0, 0, tooWide = true),
        )
        assertEquals(PanoProjection.CYLINDRICAL, PanoramaPlan.autoProjection(row, 3000))
        // Two rows, very wide: spherical.
        val rows = mapOf(
            PanoProjection.SPHERICAL to layout(PanoProjection.SPHERICAL, 20000, 6000),
            PanoProjection.CYLINDRICAL to layout(PanoProjection.CYLINDRICAL, 20000, 7000),
            PanoProjection.PERSPECTIVE to layout(PanoProjection.PERSPECTIVE, 0, 0, tooWide = true),
        )
        assertEquals(PanoProjection.SPHERICAL, PanoramaPlan.autoProjection(rows, 3000))
    }

    @Test
    fun namesThePanorama() {
        assertEquals("IMG_1234_Pano.jpg", PanoramaPlan.fileName("IMG_1234.JPG", dated = false))
        assertEquals("photo_Pano.jpg", PanoramaPlan.fileName(null, dated = false))
        assertEquals("IMG_1234_Pano.dng", PanoramaPlan.dngName("IMG_1234_Pano.jpg"))
        val date = GregorianCalendar(2026, 11, 8, 14, 5, 9).time
        assertEquals("Photograin_Pano_20261208_140509.jpg", PanoramaPlan.fileName("x.jpg", dated = true, now = date))
    }
}
