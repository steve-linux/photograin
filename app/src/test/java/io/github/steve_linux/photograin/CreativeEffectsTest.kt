// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.hypot

class CreativeEffectsTest {
    @Test fun effectsAreOffByDefault() {
        val a = Adjustments()
        assertNull(ShaderParams.halation(a))
        assertNull(ShaderParams.lightRays(a))
        assertArrayEquals(floatArrayOf(0f, 0f), ShaderParams.motionVector(a), 0f)
        assertEquals(0f, ShaderParams.zoomUniform(a)[2], 0f)
        assertEquals(0.0, ShaderParams.streakReachPx(a, 6000), 0.0)
        // Their secondary sliders alone do nothing.
        val secondary = Adjustments(halationSize = 1f, motionAngle = 45f, zoomX = 0.1f, lightRaysLength = 1f, lightRaysX = 0.9f, fogDistance = 0f, relightX = 0.1f)
        assertNull(ShaderParams.halation(secondary))
        assertNull(ShaderParams.lightRays(secondary))
        assertEquals(0.0, ShaderParams.streakReachPx(secondary, 6000), 0.0)
    }

    @Test fun slidersAreEffects() {
        val expected = mapOf(
            "halation" to 0f, "halationSize" to 0.4f,
            "motionBlur" to 0f, "motionAngle" to 0f, "zoomBlur" to 0f, "zoomX" to 0.5f, "zoomY" to 0.5f,
            "lightRays" to 0f, "lightRaysLength" to 0.5f, "lightRaysX" to 0.5f, "lightRaysY" to 0.2f,
            "fog" to 0f, "fogDistance" to 0.4f, "relight" to 0f, "relightX" to 0.5f, "relightY" to 0.5f, "relightSize" to 0.4f,
        )
        for ((id, default) in expected) {
            val spec = Params.all.single { it.id == id }
            assertEquals(id, ToolGroup.EFFECTS, spec.group)
            assertEquals(id, default, spec.default, 0f)
            assertEquals(id, 0f, spec.min, 0f)
            assertEquals(id, if (id == "motionAngle") 180f else 1f, spec.max, 0f)
        }
        for (warmth in listOf("fogWarmth" to 0f, "relightWarmth" to 0.3f)) {
            val spec = Params.all.single { it.id == warmth.first }
            assertEquals(-1f, spec.min, 0f)
            assertEquals(warmth.second, spec.default, 0f)
        }
        for (a in listOf(Adjustments(halation = 0.3f), Adjustments(motionBlur = 0.3f), Adjustments(zoomBlur = 0.3f), Adjustments(lightRays = 0.3f), Adjustments(fog = 0.3f), Adjustments(relight = 0.3f))) {
            assertEquals(setOf(ToolGroup.EFFECTS), EditedTools.of(EditState(adjustments = a)))
        }
    }

    @Test fun halationIsATighterBloomOfTheStrongLights() {
        val thin = ShaderParams.halation(Adjustments(halation = 1f, halationSize = 0f))!!
        val wide = ShaderParams.halation(Adjustments(halation = 1f, halationSize = 1f))!!
        assertEquals(ShaderParams.HALATION_SIGMA_MIN, thin.sigmaFraction, 1e-9)
        assertEquals(ShaderParams.HALATION_SIGMA_MAX, wide.sigmaFraction, 1e-9)
        // Tighter than the widest glow, and only from lights brighter than the glow's default.
        assertTrue(wide.sigmaFraction < ShaderParams.GLOW_SIGMA_MAX)
        assertTrue(thin.threshold > Adjustments().glowThreshold)
        assertEquals(wide, ShaderParams.halation(Adjustments(halation = 1f, halationSize = 5f)))
    }

    @Test fun motionBlurFollowsItsAngle() {
        val horizontal = ShaderParams.motionVector(Adjustments(motionBlur = 1f, motionAngle = 0f))
        assertEquals(ShaderParams.MOTION_BLUR_FRACTION.toFloat(), horizontal[0], 1e-6f)
        assertEquals(0f, horizontal[1], 1e-6f)
        // 90 degrees is vertical; counterclockwise as seen, so up the photo, whose y goes down.
        val vertical = ShaderParams.motionVector(Adjustments(motionBlur = 1f, motionAngle = 90f))
        assertEquals(0f, vertical[0], 1e-6f)
        assertTrue(vertical[1] < 0f)
        val diagonal = ShaderParams.motionVector(Adjustments(motionBlur = 0.5f, motionAngle = 45f))
        assertEquals(0.5 * ShaderParams.MOTION_BLUR_FRACTION, hypot(diagonal[0].toDouble(), diagonal[1].toDouble()), 1e-6)
        assertTrue(diagonal[0] > 0f && diagonal[1] < 0f)
    }

    @Test fun zoomBlurIsCenteredWhereChosen() {
        val zoom = ShaderParams.zoomUniform(Adjustments(zoomBlur = 0.5f, zoomX = 0.25f, zoomY = 2f))
        assertEquals(0.25f, zoom[0], 0f)
        // Out-of-range values from edited recipes are clamped.
        assertEquals(1f, zoom[1], 0f)
        assertEquals((0.5 * ShaderParams.ZOOM_BLUR_FRACTION).toFloat(), zoom[2], 1e-6f)
    }

    @Test fun lightRaysReachFartherWithTheirLength() {
        val short = ShaderParams.lightRays(Adjustments(lightRays = 1f, lightRaysLength = 0f))!!
        val long = ShaderParams.lightRays(Adjustments(lightRays = 1f, lightRaysLength = 1f))!!
        assertTrue(short.reach > 0f && short.reach < long.reach)
        assertEquals(1f, long.reach, 1e-6f)
        val placed = ShaderParams.lightRays(Adjustments(lightRays = 0.4f, lightRaysX = 0.8f, lightRaysY = -1f))!!
        assertEquals(0.8f, placed.x, 0f)
        assertEquals(0f, placed.y, 0f)
        assertEquals(0.4f, placed.amount, 0f)
    }

    @Test fun effectsLookTheSameInPreviewAndExport() {
        // Every reach is a fraction of the output, so a small preview and a full-size export
        // blur and spread over the same part of the photo.
        val a = Adjustments(halation = 1f, motionBlur = 1f, zoomBlur = 1f)
        assertEquals(ShaderParams.halation(a)!!.sigmaPx(1000) * 6, ShaderParams.halation(a)!!.sigmaPx(6000), 1e-6)
        assertEquals(ShaderParams.streakReachPx(a, 1000) * 6, ShaderParams.streakReachPx(a, 6000), 1e-6)
    }

    @Test fun exportTilesLeaveRoomForTheEffects() {
        val long = 8000
        val masks = emptyList<LocalAdjustment>()
        val plain = ShaderParams.tileMarginPx(long, masks, Adjustments())
        val halation = Adjustments(halation = 1f, halationSize = 1f)
        val sigma = ShaderParams.halation(halation)!!.sigmaPx(long)
        assertTrue(ShaderParams.tileMarginPx(long, masks, halation) >= 3 * sigma + ShaderParams.glowDownsample(sigma))
        for (a in listOf(Adjustments(motionBlur = 1f), Adjustments(zoomBlur = 1f), Adjustments(motionBlur = 1f, zoomBlur = 1f, motionAngle = 30f))) {
            val margin = ShaderParams.tileMarginPx(long, masks, a)
            assertTrue(margin >= ShaderParams.streakReachPx(a, long))
            assertTrue(margin >= plain)
        }
        // The zoom's longest streak is at the corner farthest from its center.
        val corner = Adjustments(zoomBlur = 1f, zoomX = 0f, zoomY = 0f)
        assertTrue(ShaderParams.streakReachPx(corner, long) >= 0.5 * ShaderParams.ZOOM_BLUR_FRACTION * hypot(1.0, 1.0) * long - 1e-6)
        // The light rays gather from a copy of the whole photo, so they need no margin.
        assertEquals(plain, ShaderParams.tileMarginPx(long, masks, Adjustments(lightRays = 1f)))
    }

    @Test fun presetsAndRecipesCarryTheEffects() {
        val effects = Adjustments(
            halation = 0.5f, halationSize = 0.7f, motionBlur = 0.2f, motionAngle = 30f,
            zoomBlur = 0.3f, zoomX = 0.4f, zoomY = 0.6f,
            lightRays = 0.6f, lightRaysLength = 0.8f, lightRaysX = 0.3f, lightRaysY = 0.1f,
            fog = 0.4f, fogDistance = 0.6f, fogWarmth = -0.2f, relight = 0.5f, relightX = 0.2f, relightY = 0.7f,
            relightSize = 0.3f, relightWarmth = 0.6f,
        )
        val applied = Preset(id = "p", name = "p", adjustments = effects).applyTo(Adjustments())
        assertEquals(effects, applied)
        val json = Json { ignoreUnknownKeys = true }
        assertEquals(applied, json.decodeFromString(Adjustments.serializer(), json.encodeToString(Adjustments.serializer(), applied)))
    }

    @Test fun recipesSavedBeforeTheEffectsStillLoad() {
        val json = Json { ignoreUnknownKeys = true }
        val old = json.decodeFromString(Adjustments.serializer(), """{"glow":0.4}""")
        assertEquals(Adjustments(glow = 0.4f), old)
        assertNull(ShaderParams.halation(old))
        assertNull(ShaderParams.lightRays(old))
    }

    @Test fun fogAndAddedLightNeedTheDepth() {
        assertFalse(ShaderParams.usesDepth(Adjustments()))
        assertFalse(ShaderParams.usesDepth(Adjustments(fogDistance = 1f, relightSize = 1f, relightX = 0.1f)))
        assertTrue(ShaderParams.usesDepth(Adjustments(fog = 0.2f)))
        assertTrue(ShaderParams.usesDepth(Adjustments(relight = 0.2f)))
        // The export works the depth out for them, as for a depth mask.
        assertTrue(io.github.steve_linux.photograin.data.DepthEstimator.needed(EditState(adjustments = Adjustments(fog = 0.5f))))
        assertFalse(io.github.steve_linux.photograin.data.DepthEstimator.needed(EditState()))
    }

    @Test fun fogStartsFartherWithItsDistance() {
        val near = ShaderParams.fogUniform(Adjustments(fog = 1f, fogDistance = 0f))
        val far = ShaderParams.fogUniform(Adjustments(fog = 1f, fogDistance = 1f))
        assertEquals(0f, near[1], 0f)
        assertEquals(ShaderParams.FOG_START_MAX, far[1], 1e-6f)
        val cool = ShaderParams.fogColor(Adjustments(fogWarmth = -1f))
        val warm = ShaderParams.fogColor(Adjustments(fogWarmth = 1f))
        assertTrue(cool[2] > cool[0] && warm[0] > warm[2])
    }

    @Test fun addedLightKeepsItsBrightnessWhateverItsColor() {
        for (w in listOf(-1f, 0f, 0.3f, 1f)) {
            val g = ShaderParams.relightColor(Adjustments(relightWarmth = w))
            assertEquals(1.0, 0.2126 * g[0] + 0.7152 * g[1] + 0.0722 * g[2], 1e-5)
        }
        val warm = ShaderParams.relightColor(Adjustments(relightWarmth = 1f))
        assertTrue(warm[0] > warm[2])
        val spot = ShaderParams.relightUniform(Adjustments(relight = 1f, relightSize = 0f))
        val wide = ShaderParams.relightUniform(Adjustments(relight = 1f, relightSize = 1f))
        assertEquals(ShaderParams.RELIGHT_REACH_MIN, spot[3], 1e-6f)
        assertEquals(ShaderParams.RELIGHT_REACH_MAX, wide[3], 1e-6f)
    }

    @Test fun videosLeaveOutWhatNeedsTheDepth() {
        assertFalse("fog" in VideoAdjustments.parameterIds)
        assertFalse("relightX" in VideoAdjustments.parameterIds)
        val sanitized = VideoAdjustments.sanitize(Adjustments(fog = 0.5f, relight = 0.5f, halation = 0.5f))
        assertEquals(0f, sanitized.fog, 0f)
        assertEquals(0f, sanitized.relight, 0f)
        assertEquals(0.5f, sanitized.halation, 0f)
    }

    @Test fun videosTakeTheEffects() {
        for (id in listOf("halation", "motionBlur", "zoomBlur", "lightRays")) assertTrue(id in VideoAdjustments.parameterIds)
    }
}
