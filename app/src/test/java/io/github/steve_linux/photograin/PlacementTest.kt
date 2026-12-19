// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import org.junit.Assert.*
import org.junit.Test

class PlacementTest {
    @Test fun unmovedSubjectKeepsTheMapping() {
        val plain = GeometryMapper(400, 300, BaseOrientation(), Geometry())
        val placed = GeometryMapper(400, 300, BaseOrientation(), Geometry(), Placement())
        assertEquals(plain.outputToSource(), placed.outputToSource())
    }

    @Test fun movedSubjectShowsThePhotoShifted() {
        // Moved right by a quarter of the frame: the output point at x = 0.75 shows the source middle.
        val m = GeometryMapper(400, 300, BaseOrientation(), Geometry(), Placement(x = 0.25f))
            .normalizedOutputToSource()
        val p = m.apply(0.75, 0.5)
        assertEquals(0.5, p.x, 1e-9)
        assertEquals(0.5, p.y, 1e-9)
    }

    @Test fun enlargedSubjectGrowsAroundTheCentre() {
        val m = GeometryMapper(400, 300, BaseOrientation(), Geometry(), Placement(scale = 2f))
            .normalizedOutputToSource()
        val corner = m.apply(0.0, 0.0)
        assertEquals(0.25, corner.x, 1e-9)
        assertEquals(0.25, corner.y, 1e-9)
        assertEquals(0.5, m.apply(0.5, 0.5).x, 1e-9)
    }

    @Test fun unmovedBackdropIsTheCoverFit() {
        val map = ShaderParams.backdropMap(3000, 2000, 1920, 1080)
        val uv = ShaderParams.backdropUv(3000, 2000, 1920, 1080, Placement())
        val p = uv.apply(0.0, 1.0)
        assertEquals(0.5 + -0.5 * map[2], p.x, 1e-6)
        assertEquals(1.0, p.y, 1e-6)
    }

    @Test fun movedBackdropFollowsTheFinger() {
        // Enlarged twice and moved down by half the frame: the bottom of the frame shows its middle.
        val uv = ShaderParams.backdropUv(400, 300, 800, 600, Placement(y = 0.5f, scale = 2f))
        assertEquals(0.5, uv.apply(0.5, 1.0).y, 1e-6)
    }

    /** Every corner of the frame lands on the picture: no empty, black part. */
    private fun assertCovers(uv: io.github.steve_linux.photograin.math.Affine) {
        for ((x, y) in listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0)) {
            val p = uv.apply(x, y)
            assertTrue("corner $x,$y -> $p", p.x in -1e-6..1.000001 && p.y in -1e-6..1.000001)
        }
    }

    @Test fun backdropDraggedPastTheEdgeStillCoversTheFrame() {
        val uv = ShaderParams.backdropUv(400, 300, 800, 600, Placement(x = 0.6f, y = -0.4f))
        assertCovers(uv)
        // It stops at the edge: the frame's left side shows the picture's left edge.
        assertEquals(0.0, uv.apply(0.0, 0.5).x, 1e-6)
    }

    @Test fun turnedBackdropGrowsToCoverTheCorners() {
        for (deg in listOf(10f, 45f, -30f, 90f, 170f)) {
            assertCovers(ShaderParams.backdropUv(400, 300, 1920, 1080, Placement(x = 0.3f, rotation = deg)))
            assertCovers(ShaderParams.backdropUv(300, 400, 1000, 1000, Placement(y = -0.2f, scale = 0.5f, rotation = deg)))
        }
    }

    @Test fun coveringPlacementIsLeftAlone() {
        val p = Placement(x = 0.1f, scale = 1.5f, rotation = 5f)
        assertSame(p, ShaderParams.coveringBackdrop(400, 300, 800, 600, p))
    }

    @Test fun gesturesStayInRange() {
        val p = Placement().moved(5f, -5f, 100f, 200f)
        assertEquals(Placement.MAX_SHIFT, p.x)
        assertEquals(-Placement.MAX_SHIFT, p.y)
        assertEquals(Placement.MAX_SCALE, p.scale)
        assertEquals(-160f, p.rotation, 1e-4f)
        assertEquals(Placement.MIN_SCALE, Placement().moved(0f, 0f, 0.001f, 0f).scale)
    }

    @Test fun placementsSurviveTheRecipe() {
        val edit = EditState(
            masks = listOf(
                LocalAdjustment(
                    mask = Mask(MaskType.SUBJECT), background = Background.COLOR,
                    subjectPlacement = Placement(0.1f, -0.2f, 1.5f, 12f),
                    backgroundPlacement = Placement(scale = 2f),
                ),
            ),
        )
        assertEquals(edit, EditState.fromJson(edit.toJson()))
        assertEquals(Placement(0.1f, -0.2f, 1.5f, 12f), LocalAdjustment.subjectPlacement(edit.masks))
        // Without a cutout the subject stays where it is.
        val kept = edit.copy(masks = edit.masks.map { it.copy(background = Background.KEEP) })
        assertTrue(LocalAdjustment.subjectPlacement(kept.masks).isIdentity)
    }
}
