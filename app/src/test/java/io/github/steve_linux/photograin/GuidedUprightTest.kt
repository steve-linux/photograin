// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.math.Affine
import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.math.Vec2
import io.github.steve_linux.photograin.math.then
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.Geometry
import io.github.steve_linux.photograin.model.GeometryMapper
import io.github.steve_linux.photograin.model.Guide
import io.github.steve_linux.photograin.model.GuidedUpright
import io.github.steve_linux.photograin.model.flippedHorizontally
import io.github.steve_linux.photograin.model.flippedVertically
import io.github.steve_linux.photograin.model.rotatedClockwise
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2

class GuidedUprightTest {
    private val w = 1200.0
    private val h = 900.0

    /** A facade seen from below and a little from the side, with the camera tilted [rollDeg]. */
    private fun camera(vertical: Double, horizontal: Double, rollDeg: Double): Homography {
        val toUnit = Affine.translate(-w / 2, -h / 2).then(Affine.scale(2 / w, 2 / h))
        return toUnit.then(Homography(g = horizontal, h = vertical)).then(toUnit.inverse())
            .then(Affine.rotateAround(rollDeg * PI / 180, w / 2, h / 2))
    }

    private fun guide(p: Homography, x0: Double, y0: Double, x1: Double, y1: Double): Guide {
        val a = p.apply(x0, y0)
        val b = p.apply(x1, y1)
        return Guide((a.x / w).toFloat(), (a.y / h).toFloat(), (b.x / w).toFloat(), (b.y / h).toFloat())
    }

    /** Tilt from upright, in degrees, of the scene's vertical at [x] once photographed and corrected. */
    private fun verticalTilt(fix: Homography, p: Homography, x: Double): Double {
        val a = fix.apply(p.apply(x, 150.0))
        val b = fix.apply(p.apply(x, 750.0))
        return atan2(b.x - a.x, b.y - a.y) * 180 / PI
    }

    private fun horizontalTilt(fix: Homography, p: Homography, y: Double): Double {
        val a = fix.apply(p.apply(200.0, y))
        val b = fix.apply(p.apply(1000.0, y))
        return atan2(b.y - a.y, b.x - a.x) * 180 / PI
    }

    @Test
    fun twoVerticalsMakeEveryVerticalUpright() {
        val p = camera(vertical = 0.25, horizontal = 0.0, rollDeg = 2.0)
        val guides = listOf(guide(p, 300.0, 150.0, 300.0, 750.0), guide(p, 900.0, 200.0, 900.0, 700.0))
        val fix = GuidedUpright.correction(guides, w, h)
        assertNotNull(fix)
        for (x in listOf(150.0, 300.0, 600.0, 900.0, 1100.0)) assertEquals(0.0, verticalTilt(fix!!, p, x), 0.05)
        // Square to the verticals: the photo is levelled, not sheared.
        assertEquals(0.0, horizontalTilt(fix!!, p, 450.0), 0.3)
    }

    @Test
    fun fourGuidesSquareTheFacade() {
        val p = camera(vertical = 0.2, horizontal = 0.15, rollDeg = -3.0)
        val guides = listOf(
            guide(p, 250.0, 150.0, 250.0, 750.0), guide(p, 950.0, 150.0, 950.0, 750.0),
            guide(p, 250.0, 200.0, 950.0, 200.0), guide(p, 250.0, 700.0, 950.0, 700.0),
        )
        val fix = GuidedUpright.correction(guides, w, h)!!
        for (x in listOf(100.0, 600.0, 1100.0)) assertEquals(0.0, verticalTilt(fix, p, x), 0.05)
        for (y in listOf(100.0, 450.0, 800.0)) assertEquals(0.0, horizontalTilt(fix, p, y), 0.05)
    }

    @Test
    fun threeVerticalsAreFittedTogether() {
        val p = camera(vertical = -0.2, horizontal = 0.0, rollDeg = 0.0)
        // The third is drawn a little off, as a finger would.
        val guides = listOf(
            guide(p, 200.0, 150.0, 200.0, 750.0), guide(p, 600.0, 150.0, 600.0, 750.0),
            guide(p, 1000.0, 150.0, 1001.5, 750.0),
        )
        val fix = GuidedUpright.correction(guides, w, h)!!
        for (x in listOf(200.0, 600.0, 1000.0)) assertEquals(0.0, verticalTilt(fix, p, x), 0.2)
    }

    @Test
    fun oneVerticalOnlyRotates() {
        val p = camera(vertical = 0.0, horizontal = 0.0, rollDeg = 4.0)
        val fix = GuidedUpright.correction(listOf(guide(p, 700.0, 100.0, 700.0, 800.0)), w, h)!!
        assertEquals(0.0, verticalTilt(fix, p, 200.0), 0.01)
        assertEquals(0.0, horizontalTilt(fix, p, 450.0), 0.01)
        // A rotation keeps distances.
        val a = fix.apply(100.0, 100.0)
        val b = fix.apply(1100.0, 800.0)
        assertEquals(Math.hypot(1000.0, 700.0), Math.hypot(b.x - a.x, b.y - a.y), 1.0)
    }

    @Test
    fun horizontalsOnlyLevelThePhoto() {
        val p = camera(vertical = 0.0, horizontal = 0.0, rollDeg = -5.0)
        val guides = listOf(guide(p, 200.0, 300.0, 1000.0, 300.0), guide(p, 200.0, 650.0, 1000.0, 650.0))
        val fix = GuidedUpright.correction(guides, w, h)!!
        assertEquals(0.0, horizontalTilt(fix, p, 450.0), 0.05)
        assertEquals(0.0, verticalTilt(fix, p, 600.0), 0.05)
    }

    @Test
    fun crossingOrTinyLinesGiveNothing() {
        // Two "verticals" crossing in the middle of the photo.
        val crossing = listOf(Guide(0.4f, 0.1f, 0.6f, 0.9f), Guide(0.6f, 0.1f, 0.4f, 0.9f))
        assertNull(GuidedUpright.correction(crossing, w, h))
        assertNull(GuidedUpright.correction(listOf(Guide(0.5f, 0.5f, 0.501f, 0.502f)), w, h))
        assertNull(GuidedUpright.correction(emptyList(), w, h))
    }

    @Test
    fun guidesReplaceTheFourPointsInTheMapper() {
        val p = camera(vertical = 0.25, horizontal = 0.0, rollDeg = 0.0)
        val guides = listOf(guide(p, 300.0, 150.0, 300.0, 750.0), guide(p, 900.0, 150.0, 900.0, 750.0))
        val m = GeometryMapper(1200, 900, BaseOrientation(), Geometry(guides = guides))
        assertTrue(m.hasGuidedCorrection)
        val a = m.sourceToFrame.apply(p.apply(600.0, 150.0))
        val b = m.sourceToFrame.apply(p.apply(600.0, 750.0))
        assertEquals(a.x, b.x, 0.05)
    }

    @Test
    fun scaleStretchAndOffsetAreAroundTheMiddle() {
        val m = GeometryMapper(1200, 900, BaseOrientation(), Geometry(scale = 1.5f))
        val c = m.sourceToFrame.apply(600.0, 450.0)
        assertEquals(600.0, c.x, 1e-6)
        assertEquals(450.0, c.y, 1e-6)
        val e = m.sourceToFrame.apply(700.0, 450.0)
        assertEquals(750.0, e.x, 1e-6)

        val stretched = GeometryMapper(1200, 900, BaseOrientation(), Geometry(stretch = 1f))
        val s = stretched.sourceToFrame.apply(700.0, 550.0)
        // Twice as wide as tall: sqrt 2 wider, sqrt 2 less tall.
        assertEquals(600 + 100 * Math.sqrt(2.0), s.x, 1e-6)
        assertEquals(450 + 100 / Math.sqrt(2.0), s.y, 1e-6)

        val moved = GeometryMapper(1200, 900, BaseOrientation(), Geometry(offsetX = 0.5f, offsetY = -1f))
        val o = moved.sourceToFrame.apply(600.0, 450.0)
        assertEquals(900.0, o.x, 1e-6)
        assertEquals(0.0, o.y, 1e-6)
    }

    @Test
    fun rotatingAndMirroringCarryTheGuidesAndTransformAlong() {
        val p = camera(vertical = 0.2, horizontal = 0.1, rollDeg = 2.0)
        val g = Geometry(
            straighten = 1.5f,
            guides = listOf(
                guide(p, 300.0, 150.0, 300.0, 750.0), guide(p, 900.0, 150.0, 900.0, 750.0),
                guide(p, 300.0, 250.0, 900.0, 250.0),
            ),
            scale = 1.2f, stretch = 0.4f, offsetX = 0.1f, offsetY = -0.15f,
        )
        val base = GeometryMapper(1200, 900, BaseOrientation(), g)
        val turned = GeometryMapper(1200, 900, BaseOrientation(), g.rotatedClockwise())
        val flippedH = GeometryMapper(1200, 900, BaseOrientation(), g.flippedHorizontally())
        val flippedV = GeometryMapper(1200, 900, BaseOrientation(), g.flippedVertically())
        assertTrue(base.hasGuidedCorrection && turned.hasGuidedCorrection)
        for (s in listOf(Vec2(100.0, 100.0), Vec2(600.0, 450.0), Vec2(1000.0, 300.0), Vec2(250.0, 800.0))) {
            val f = base.sourceToFrame.apply(s)
            val t = turned.sourceToFrame.apply(s)
            assertEquals(base.frameHeight - f.y, t.x, 0.05)
            assertEquals(f.x, t.y, 0.05)
            val fh = flippedH.sourceToFrame.apply(s)
            assertEquals(base.frameWidth - f.x, fh.x, 0.05)
            assertEquals(f.y, fh.y, 0.05)
            val fv = flippedV.sourceToFrame.apply(s)
            assertEquals(f.x, fv.x, 0.05)
            assertEquals(base.frameHeight - f.y, fv.y, 0.05)
        }
    }

    @Test
    fun guidesAreTakenAsVerticalOrHorizontalByTheirSlope() {
        assertTrue(Guide(0.5f, 0.1f, 0.55f, 0.9f).isVertical(w, h))
        assertTrue(!Guide(0.1f, 0.5f, 0.9f, 0.45f).isVertical(w, h))
    }
}
