// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GlowTest {
    @Test fun glowIsOffByDefault() {
        assertNull(ShaderParams.glow(Adjustments()))
        // Size and threshold alone do nothing: the blur is only worked out with some glow.
        assertNull(ShaderParams.glow(Adjustments(glowSize = 1f, glowThreshold = 0f)))
        assertNotNull(ShaderParams.glow(Adjustments(glow = 0.3f)))
    }

    @Test fun glowSlidersAreEffects() {
        for ((id, default) in listOf("glow" to 0f, "glowSize" to 0.5f, "glowThreshold" to 0.6f)) {
            val spec = Params.all.single { it.id == id }
            assertEquals(ToolGroup.EFFECTS, spec.group)
            assertEquals(0f, spec.min, 0f)
            assertEquals(1f, spec.max, 0f)
            assertEquals(default, spec.default, 0f)
        }
        assertEquals(setOf(ToolGroup.EFFECTS), EditedTools.of(EditState(adjustments = Adjustments(glow = 0.4f))))
    }

    @Test fun sizeSpreadsTheGlowFromTightToWide() {
        val tight = ShaderParams.glow(Adjustments(glow = 1f, glowSize = 0f))!!
        val mid = ShaderParams.glow(Adjustments(glow = 1f, glowSize = 0.5f))!!
        val wide = ShaderParams.glow(Adjustments(glow = 1f, glowSize = 1f))!!
        assertEquals(ShaderParams.GLOW_SIGMA_MIN, tight.sigmaFraction, 1e-9)
        assertEquals(ShaderParams.GLOW_SIGMA_MAX, wide.sigmaFraction, 1e-9)
        assertTrue(tight.sigmaFraction < mid.sigmaFraction && mid.sigmaFraction < wide.sigmaFraction)
        // Out-of-range values from edited recipes are clamped.
        assertEquals(wide, ShaderParams.glow(Adjustments(glow = 1f, glowSize = 4f)))
        assertEquals(0f, ShaderParams.glow(Adjustments(glow = 1f, glowThreshold = -1f))!!.threshold, 0f)
    }

    @Test fun glowLooksTheSameInPreviewAndExport() {
        // The reach is a fraction of the output, so a small preview and a full-size export
        // spread the glow over the same part of the photo.
        val glow = ShaderParams.glow(Adjustments(glow = 1f, glowSize = 0.7f))!!
        assertEquals(glow.sigmaPx(1000) * 6, glow.sigmaPx(6000), 1e-6)
    }

    @Test fun thresholdRaisesWhereTheGlowStarts() {
        val all = ShaderParams.glowKnee(0f)
        val default = ShaderParams.glowKnee(0.6f)
        val highlights = ShaderParams.glowKnee(1f)
        assertEquals(0f, all[0], 0f)
        assertTrue(default[0] > all[0] && highlights[0] > default[0])
        // Even at the top, pure white still glows fully.
        assertTrue(highlights[0] + highlights[1] <= 1f)
    }

    @Test fun exportTilesLeaveRoomForTheGlow() {
        val long = 8000
        val masks = emptyList<LocalAdjustment>()
        val plain = ShaderParams.tileMarginPx(long, masks)
        assertEquals(plain, ShaderParams.tileMarginPx(long, masks, Adjustments()))
        for (size in listOf(0f, 0.5f, 1f)) {
            val a = Adjustments(glow = 1f, glowSize = size)
            val sigma = ShaderParams.glow(a)!!.sigmaPx(long)
            val margin = ShaderParams.tileMarginPx(long, masks, a)
            // The blur reaches 3 sigmas (its kernel's taps), so tiles show no seams.
            assertTrue("size $size", margin >= 3 * sigma + ShaderParams.glowDownsample(sigma))
            assertTrue(margin >= plain)
        }
        // A lens blur that needs more room keeps it.
        val blurred = listOf(LocalAdjustment(mask = Mask(MaskType.FULL), blur = 1f))
        assertTrue(ShaderParams.tileMarginPx(long, blurred, Adjustments(glow = 1f, glowSize = 0f)) >= ShaderParams.tileMarginPx(long, blurred))
    }

    @Test fun glowBlurKernelCoversItsSigma() {
        // As for the local blur, the downsampling leaves the kernel's 12 taps at least 3 sigmas.
        for (sigma in listOf(1.0, 5.0, 40.0, 320.0)) {
            val down = ShaderParams.glowDownsample(sigma)
            assertTrue(down >= 2)
            assertTrue("sigma $sigma", sigma / down * 3 <= ShaderParams.BLUR_TAPS)
        }
    }

    @Test fun presetsAndRecipesCarryTheGlow() {
        val preset = Preset(id = "p", name = "p", adjustments = Adjustments(glow = 0.5f, glowSize = 0.8f, glowThreshold = 0.3f))
        val applied = preset.applyTo(Adjustments())
        assertEquals(0.5f, applied.glow, 0f)
        assertEquals(0.8f, applied.glowSize, 0f)
        assertEquals(0.3f, applied.glowThreshold, 0f)
        val json = Json { ignoreUnknownKeys = true }
        val saved = json.encodeToString(Adjustments.serializer(), applied)
        assertEquals(applied, json.decodeFromString(Adjustments.serializer(), saved))
    }

    @Test fun recipesSavedBeforeTheGlowStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(Adjustments.serializer(), """{"grain":0.4}""")
        assertEquals(0f, old.glow, 0f)
        assertEquals(0.5f, old.glowSize, 0f)
        assertEquals(0.6f, old.glowThreshold, 0f)
        assertNull(ShaderParams.glow(old))
    }
}
