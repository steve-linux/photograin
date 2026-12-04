// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.PhotoTraits
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PresetAdvisor
import io.github.steve_linux.photograin.model.SuggestionReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetAdvisorTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun keys(traits: PhotoTraits, pack: Boolean = false) =
        PresetAdvisor.suggest(traits, pack).map { it.preset!!.builtIn }

    @Test fun measuresTonesAndColors() {
        val dark = PhotoTraits.measure(IntArray(100) { rgb(20, 20, 20) }, 10, 10)
        assertTrue(dark.meanLuminance < 0.1f)
        assertEquals(0f, dark.saturation, 1e-4f)
        assertNull(dark.sky)

        val green = PhotoTraits.measure(IntArray(100) { rgb(40, 160, 40) }, 10, 10)
        assertEquals(1f, green.greenery, 1e-4f)

        val warm = PhotoTraits.measure(IntArray(100) { rgb(200, 140, 80) }, 10, 10)
        assertTrue(warm.warmth > 0.3f)
    }

    @Test fun skyIsMeasuredWhereTheMaskIs() {
        // Top half orange sky, bottom half gray ground.
        val pixels = IntArray(100) { if (it < 50) rgb(240, 120, 40) else rgb(100, 100, 100) }
        val sky = ByteArray(100) { if (it < 50) 255.toByte() else 0 }
        val traits = PhotoTraits.measure(pixels, 10, 10, sky)
        assertEquals(0.5f, traits.sky!!, 1e-3f)
        assertEquals(1f, traits.skyWarm, 1e-3f)
        // The orange sky is not a cast on the ground.
        assertEquals(0f, traits.warmth, 1e-3f)
    }

    @Test fun suggestsSkyPresetsForSkies() {
        assertEquals("sky_blue", keys(PhotoTraits(sky = 0.15f)).first())
        val big = keys(PhotoTraits(sky = 0.4f))
        assertTrue("sky_dramatic" in big)
        assertEquals("sky_sunset", keys(PhotoTraits(sky = 0.3f, skyWarm = 0.6f)).first())
    }

    @Test fun suggestsPortraitPresetsForFaces() {
        val without = keys(PhotoTraits(faces = 1, largestFace = 0.08f))
        assertTrue("subject_pop" in without && "background_blur" in without)
        assertFalse("skin_smooth" in without)
        val with = keys(PhotoTraits(faces = 1, largestFace = 0.08f), pack = true)
        assertTrue("skin_smooth" in with && "eyes_bright" in with)
    }

    @Test fun suggestsFixesForTonesAndCasts() {
        assertEquals("bright", keys(PhotoTraits(meanLuminance = 0.15f, highLuminance = 0.5f)).first())
        assertTrue("clear" in keys(PhotoTraits(lowLuminance = 0.25f, highLuminance = 0.7f)))
        assertTrue("vivid" in keys(PhotoTraits(saturation = 0.1f)))
        assertTrue("bw_contrast" in keys(PhotoTraits(saturation = 0.02f)))
        assertTrue("cool" in keys(PhotoTraits(warmth = 0.2f)))
        assertTrue("warm" in keys(PhotoTraits(warmth = -0.15f)))
        assertTrue("soft" in keys(PhotoTraits(clippedHighlights = 0.1f)))
    }

    @Test fun alwaysAFewDistinctKnownPresetsWithAReason() {
        val plain = PresetAdvisor.suggest(PhotoTraits())
        assertTrue(plain.size >= 3)
        assertTrue(plain.all { it.reason == SuggestionReason.ANY })
        val busy = PresetAdvisor.suggest(
            PhotoTraits(meanLuminance = 0.2f, saturation = 0.1f, warmth = 0.2f, greenery = 0.4f, sky = 0.3f, faces = 2, largestFace = 0.05f),
            masksPack = true,
        )
        assertTrue(busy.size <= PresetAdvisor.MAX)
        assertEquals(busy.size, busy.map { it.presetId }.distinct().size)
        assertTrue(busy.all { Preset.ALL_BUILT_IN.containsKey(it.presetId) })
    }
}
