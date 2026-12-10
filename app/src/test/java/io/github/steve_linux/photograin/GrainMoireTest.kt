// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class GrainMoireTest {
    @Test fun defaultRoughnessKeepsTheGrainOfEarlierVersions() {
        assertArrayEquals(floatArrayOf(0.5f, 0f, 1f, 0f), ShaderParams.grainShape(Adjustments()), 1e-6f)
    }

    @Test fun roughnessGoesFromSoftAndEvenToHarshAndClumped() {
        val smooth = ShaderParams.grainShape(Adjustments(grainRoughness = 0f))
        val rough = ShaderParams.grainShape(Adjustments(grainRoughness = 1f))
        assertTrue(smooth[0] < 0.5f)
        assertEquals(0f, smooth[1], 0f)
        assertTrue(smooth[2] > 1f)
        assertEquals(0f, smooth[3], 0f)
        assertTrue(rough[1] > 0f)
        assertTrue(rough[2] < 1f)
        assertTrue(rough[3] > 0f)
        // Out-of-range values from older or edited recipes are clamped.
        assertArrayEquals(rough, ShaderParams.grainShape(Adjustments(grainRoughness = 3f)), 0f)
    }

    @Test fun roughnessIsAnEffectsSliderShownWithGrain() {
        val spec = Params.all.single { it.id == "grainRoughness" }
        assertEquals(ToolGroup.EFFECTS, spec.group)
        assertEquals(0.5f, spec.default, 0f)
        assertEquals(setOf(ToolGroup.EFFECTS), EditedTools.of(EditState(adjustments = Adjustments(grainRoughness = 0.9f))))
    }

    @Test fun moireIsADetailSliderOffByDefault() {
        val spec = Params.all.single { it.id == "moire" }
        assertEquals(ToolGroup.DETAIL, spec.group)
        assertEquals(0f, spec.default, 0f)
        assertEquals(setOf(ToolGroup.DETAIL), EditedTools.of(EditState(adjustments = Adjustments(moire = 0.4f))))
    }

    @Test fun moireReachGrowsWithStrength() {
        val weak = ShaderParams.moireRadiusFraction(0f)
        val strong = ShaderParams.moireRadiusFraction(1f)
        assertTrue(strong > weak)
        // Well inside the margin tiles are rendered with, so exported tiles show no seams.
        val long = 8000
        assertTrue(strong * long * 1.5 < ShaderParams.tileMarginPx(long))
    }

    @Test fun masksCarryTheirMoireRemoval() {
        val masks = listOf(
            LocalAdjustment(mask = Mask(MaskType.FULL), moire = 0.6f),
            LocalAdjustment(mask = Mask(MaskType.RADIAL), moire = -2f),
            LocalAdjustment(mask = Mask(MaskType.LINEAR), moire = 0.8f, enabled = false),
        )
        val u = ShaderParams.maskUniforms(masks)
        assertEquals(0.6f, u.moire[0], 0f)
        assertEquals(-1f, u.moire[1], 0f)
        assertEquals(0f, u.moire[2], 0f)
        assertTrue(u.removesMoire)
        assertFalse(ShaderParams.maskUniforms(listOf(masks[1])).removesMoire)
        assertTrue(LocalParams.all.any { it.id == "moire" && it.min == -1f && it.max == 1f })
    }

    @Test fun presetsKeepThePhotosMoireRemoval() {
        val preset = Preset(id = "p", name = "p", adjustments = Adjustments(contrast = 0.3f))
        assertEquals(0.7f, preset.applyTo(Adjustments(moire = 0.7f)).moire, 0f)
    }

    @Test fun recipesSavedBeforeTheSlidersStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(Adjustments.serializer(), """{"grain":0.4,"grainSize":0.6}""")
        assertEquals(0.5f, old.grainRoughness, 0f)
        assertEquals(0f, old.moire, 0f)
        val oldMask = json.decodeFromString(LocalAdjustment.serializer(), """{"exposure":0.5}""")
        assertEquals(0f, oldMask.moire, 0f)
    }
}
