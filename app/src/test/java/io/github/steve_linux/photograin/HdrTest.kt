// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.ExportFormat
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.model.AdjustmentGroup
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CopiedAdjustments
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.EditChanges
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.Hdr
import io.github.steve_linux.photograin.model.PanelReset
import io.github.steve_linux.photograin.model.Params
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.model.VideoAdjustments
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln
import kotlin.math.pow

class HdrTest {
    @Test
    fun shoulderLeavesSdrAloneAndRollsOffAboveTheKnee() {
        for (x in listOf(0f, 0.2f, 0.5f, Hdr.KNEE)) assertEquals(x, Hdr.shoulder(x), 0f)
        var last = Hdr.KNEE
        for (x in listOf(0.95f, 1f, 1.2f, 1.5f)) {
            val y = Hdr.shoulder(x)
            assertTrue("$x rolls into white", y < 1f && y > last)
            last = y
        }
        // Far above white the roll-off reaches white itself, in float, but never passes it.
        assertTrue(Hdr.shoulder(10f) <= 1f && Hdr.shoulder(10f) >= last)
        // Same slope at the knee: no visible step in a gradient.
        val slope = (Hdr.shoulder(Hdr.KNEE + 1e-3f) - Hdr.KNEE) / 1e-3f
        assertEquals(1f, slope, 0.01f)
    }

    @Test
    fun lightAboveWhiteBecomesGainAndViewersRebuildIt() {
        // A gray pushed 2 stops past white, as the shader sees it on the sRGB curve.
        val pushed = Hdr.toLinear(200f / 255f) * 4f
        val encoded = 1.055f * pushed.pow(1f / 2.4f) - 0.055f
        val sdr = Hdr.shoulder(encoded)
        val sdrLinear = Hdr.toLinear(sdr)
        val stops = Hdr.stops(pushed, sdrLinear, sdr, headroom = 2f, highlights = 0f)
        assertEquals(1.2f, stops, 0.1f)
        val code = Hdr.encodeGain(stops, 2f)
        // What an Ultra HDR viewer shows at full headroom is the light the edit asked for.
        assertEquals(pushed, Hdr.applyGain(sdrLinear, code, 2f), pushed * 1e-4f)
        // Never more than the headroom.
        assertEquals(1f, Hdr.stops(64f, 0.9f, 0.97f, headroom = 1f, highlights = 1f), 0f)
    }

    @Test
    fun highlightsLiftOnlyBrightAreas() {
        assertEquals(0f, Hdr.stops(0.2f, 0.2f, 0.48f, 2f, 1f), 0f)
        assertEquals(0f, Hdr.stops(0.25f, 0.25f, Hdr.LIFT_START, 2f, 1f), 0f)
        assertEquals(1f, Hdr.stops(1f, 1f, 1f, 2f, 0.5f), 1e-6f)
        assertEquals(0f, Hdr.stops(1f, 1f, 1f, 2f, 0f), 0f)
        assertEquals(4f, Hdr.maxBoost(2f), 0f)
        assertEquals(2f.pow(Hdr.MAX_HEADROOM), Hdr.maxBoost(9f), 0f)
        assertEquals(1.0, ln(Hdr.applyGain(1f, 0.5f, 2f).toDouble()) / ln(2.0), 1e-5)
    }

    @Test
    fun hdrSlidersSitInTheLightPanelAndOldRecipesStaySdr() {
        val old = requireNotNull(EditState.fromJson("""{"version":1,"edit":{"adjustments":{"exposure":0.5}}}"""))
        assertFalse(old.adjustments.hdr)
        assertEquals(Hdr.DEFAULT_HEADROOM, old.adjustments.hdrHeadroom, 0f)
        val light = Params.forGroup(ToolGroup.LIGHT).map { it.id }
        assertTrue(light.containsAll(Hdr.SLIDERS))
        assertEquals(Hdr.SLIDERS, light.take(2).toSet())
        val headroom = Params.all.single { it.id == "hdrHeadroom" }
        assertEquals(Hdr.MIN_HEADROOM..Hdr.MAX_HEADROOM, headroom.min..headroom.max)

        val edit = old.copy(adjustments = old.adjustments.copy(hdr = true, hdrHeadroom = 3f, hdrHighlights = 0.8f))
        assertEquals(edit, EditState.fromJson(edit.toJson()))
        assertTrue(ToolGroup.LIGHT in EditedTools.of(EditState(adjustments = Adjustments(hdr = true))))
        assertEquals(listOf(EditChanges.Area.HDR), EditChanges.between(EditState(), EditState(adjustments = Adjustments(hdr = true))).areas)
        val reset = PanelReset.panel(edit, ToolGroup.LIGHT).adjustments
        assertFalse(reset.hdr)
        assertEquals(Hdr.DEFAULT_HEADROOM, reset.hdrHeadroom, 0f)
    }

    @Test
    fun copyingLightCarriesHdrAndPresetsKeepThePhotosHdr() {
        val hdr = Adjustments(hdr = true, hdrHeadroom = 3f, hdrHighlights = 0.2f, exposure = 1f)
        val pasted = CopiedAdjustments(hdr, setOf(AdjustmentGroup.LIGHT)).applyTo(Adjustments())
        assertTrue(pasted.hdr)
        assertEquals(3f, pasted.hdrHeadroom, 0f)
        assertFalse(CopiedAdjustments(hdr, setOf(AdjustmentGroup.COLOR)).applyTo(Adjustments()).hdr)

        // A preset without HDR leaves the photo in HDR; one made in HDR brings its own settings.
        val sdrPreset = Preset("p", adjustments = Adjustments(contrast = 0.3f))
        val applied = sdrPreset.applyTo(hdr)
        assertTrue(applied.hdr)
        assertEquals(3f, applied.hdrHeadroom, 0f)
        assertEquals(0.3f, applied.contrast, 0f)
        val hdrPreset = Preset("h", adjustments = Adjustments(hdr = true, hdrHeadroom = 1.5f))
        assertEquals(1.5f, hdrPreset.applyTo(Adjustments()).hdrHeadroom, 0f)
        assertTrue(hdrPreset.applyTo(Adjustments()).hdr)
    }

    @Test
    fun ultraHdrOnlyForJpegOutsideAdobeRgbAndNeverForVideo() {
        assertTrue(ExportOptions().writesUltraHdr)
        assertFalse(ExportOptions(ultraHdr = false).writesUltraHdr)
        assertFalse(ExportOptions(format = ExportFormat.PNG).writesUltraHdr)
        assertTrue(ExportOptions(colorProfile = ColorProfile.DISPLAY_P3).writesUltraHdr)
        assertFalse(ExportOptions(colorProfile = ColorProfile.ADOBE_RGB).writesUltraHdr)
        assertFalse(VideoAdjustments.sanitize(Adjustments(hdr = true)).hdr)
        assertTrue(VideoAdjustments.parameterIds.none { it in Hdr.SLIDERS })
    }
}
