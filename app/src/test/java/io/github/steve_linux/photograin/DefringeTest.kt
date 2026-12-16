// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Defringe
import io.github.steve_linux.photograin.model.EditChanges
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.PanelReset
import io.github.steve_linux.photograin.model.ToolGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefringeTest {
    /** [fringe] on [count] pixels among neutral grays, as a fingertip over a thin fringe. */
    private fun patch(fringe: FloatArray, count: Int, total: Int = 49): FloatArray {
        val out = FloatArray(total * 3)
        for (i in 0 until total) {
            val c = if (i < count) fringe else floatArrayOf(0.5f, 0.5f, 0.5f)
            c.copyInto(out, 3 * i)
        }
        return out
    }

    @Test fun offByDefault() {
        assertFalse(Defringe().isActive)
        assertFalse(EditState().hasOptics)
        assertTrue(EditState(defringe = Defringe(greenAmount = 0.2f)).hasOptics)
    }

    @Test fun eyedropperOnPurpleSetsThePurpleRangeAroundIt() {
        // Hue about 285 degrees.
        val picked = Defringe().pick(patch(floatArrayOf(0.6f, 0.2f, 0.9f), 6))!!
        assertEquals(Defringe.PICK_AMOUNT, picked.purpleAmount)
        assertEquals(0f, picked.greenAmount)
        assertTrue(picked.purpleHueLow < 274f && picked.purpleHueHigh > 274f)
        assertEquals(2 * Defringe.PICK_HALF_SPAN, picked.purpleHueHigh - picked.purpleHueLow, 1e-3f)
    }

    @Test fun eyedropperOnGreenKeepsTheAmountAlreadySet() {
        val start = Defringe(greenAmount = 0.8f, purpleAmount = 0.3f)
        val picked = start.pick(patch(floatArrayOf(0.3f, 0.7f, 0.25f), 4))!!
        assertEquals(0.8f, picked.greenAmount)
        assertEquals(0.3f, picked.purpleAmount)
        val hue = 114f
        assertTrue(picked.greenHueLow < hue && picked.greenHueHigh > hue)
    }

    @Test fun eyedropperRangeStaysInsideItsColors() {
        // Pure blue, 240 degrees: near the start of the purple hues.
        val picked = Defringe().pick(patch(floatArrayOf(0.1f, 0.1f, 0.9f), 5))!!
        assertEquals(Defringe.PURPLE_HUES.start, picked.purpleHueLow, 1e-3f)
    }

    @Test fun neutralOrRedIsNotAFringe() {
        assertNull(Defringe().pick(patch(floatArrayOf(0.5f, 0.5f, 0.5f), 49)))
        assertNull(Defringe().pick(patch(floatArrayOf(0.9f, 0.2f, 0.1f), 10)))
    }

    @Test fun sanitizedKeepsRangesOrderedWideAndInside() {
        val s = Defringe(purpleAmount = 2f, purpleHueLow = 300f, purpleHueHigh = 299f, greenHueLow = 0f, greenHueHigh = 500f).sanitized()
        assertEquals(1f, s.purpleAmount)
        assertTrue(s.purpleHueHigh - s.purpleHueLow >= Defringe.MIN_SPAN - 1e-3f)
        assertEquals(Defringe.GREEN_HUES.start, s.greenHueLow)
        assertEquals(Defringe.GREEN_HUES.endInclusive, s.greenHueHigh)
    }

    @Test fun opticsResetAndChangesIncludeDefringe() {
        val edit = EditState(defringe = Defringe(purpleAmount = 0.4f))
        assertTrue(ToolGroup.OPTICS in EditedTools.of(edit))
        assertEquals(Defringe(), PanelReset.panel(edit, ToolGroup.OPTICS).defringe)
        assertEquals(listOf(EditChanges.Area.OPTICS), EditChanges.between(EditState(), edit).areas)
    }

    @Test fun survivesTheRecipe() {
        val edit = EditState(defringe = Defringe(greenAmount = 0.25f, greenHueLow = 90f, greenHueHigh = 140f))
        assertEquals(edit, EditState.fromJson(edit.toJson()))
    }

    @Test fun defaultRangesCoverTheUsualFringeHues() {
        val d = Defringe()
        for (hue in listOf(85f, 100f, 120f, 140f, 155f)) assertTrue("green $hue", hue in d.greenHueLow..d.greenHueHigh)
        for (hue in listOf(260f, 280f, 300f, 315f)) assertTrue("purple $hue", hue in d.purpleHueLow..d.purpleHueHigh)
    }
}
