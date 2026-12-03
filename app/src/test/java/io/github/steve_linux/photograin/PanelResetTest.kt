// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import org.junit.Assert.*
import org.junit.Test

class PanelResetTest {
    private val edited = EditState(
        adjustments = Adjustments(
            exposure = 0.5f, contrast = 0.2f, temperature = 0.3f, saturation = -0.4f,
            sharpness = 0.6f, noiseReduction = 0.2f, texture = 0.3f, clarity = 0.1f,
            vignette = -0.5f, grain = 0.4f,
            hsl = Hsl().withHue(HslBand.RED, 0.5f),
        ),
        geometry = Geometry(straighten = 3f),
        frame = Frame(style = FrameStyle.BORDER),
        texts = listOf(TextItem("ciao")),
        lensDistortion = 0.2f,
        removeChromaticAberration = true,
    )

    @Test fun eachPanelResetClearsOnlyItsOwnDot() {
        val before = EditedTools.of(edited)
        for (panel in PanelReset.resettable) {
            assertTrue("$panel should start edited", panel in before)
            val after = EditedTools.of(PanelReset.panel(edited, panel))
            assertFalse("$panel still edited after its reset", panel in after)
            assertEquals("reset of $panel touched other panels", before - panel, after)
        }
    }

    @Test fun lightResetKeepsColorAndCrop() {
        val reset = PanelReset.panel(edited, ToolGroup.LIGHT)
        assertEquals(0f, reset.adjustments.exposure)
        assertEquals(0.3f, reset.adjustments.temperature)
        assertEquals(3f, reset.geometry.straighten)
    }

    @Test fun detailResetLeavesTextureWithEffects() {
        val reset = PanelReset.panel(edited, ToolGroup.DETAIL)
        assertEquals(0f, reset.adjustments.sharpness)
        assertEquals(0.3f, reset.adjustments.texture)
        val effects = PanelReset.panel(edited, ToolGroup.EFFECTS)
        assertEquals(0f, effects.adjustments.texture)
        assertEquals(0.35f, effects.adjustments.grainSize)
        // The frame and texts have their own panel now.
        assertEquals(edited.texts, effects.texts)
        val graphics = PanelReset.panel(edited, ToolGroup.DECOR)
        assertTrue(graphics.texts.isEmpty())
        assertEquals(Frame(), graphics.frame)
        assertEquals(edited.adjustments, graphics.adjustments)
    }

    @Test fun resetAdjustmentsKeepsOnlyTheCrop() {
        val reset = PanelReset.adjustments(edited)
        assertEquals(EditState(geometry = edited.geometry), reset)
        assertEquals(setOf(ToolGroup.CROP), EditedTools.of(reset))
    }
}
