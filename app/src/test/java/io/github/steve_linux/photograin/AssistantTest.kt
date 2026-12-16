// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.ActionTarget
import io.github.steve_linux.photograin.model.AdviceKind
import io.github.steve_linux.photograin.model.AssistantActions
import io.github.steve_linux.photograin.model.AssistantPrompt
import io.github.steve_linux.photograin.model.EditAdvisor
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.FaceBox
import io.github.steve_linux.photograin.model.FrameTones
import io.github.steve_linux.photograin.model.Geometry
import io.github.steve_linux.photograin.model.PhotoFacts
import io.github.steve_linux.photograin.model.PhotoTraits
import io.github.steve_linux.photograin.model.ShootingAction
import io.github.steve_linux.photograin.model.ShootingAdvisor
import io.github.steve_linux.photograin.model.ShootingCoach
import io.github.steve_linux.photograin.model.ShootingHintKind
import io.github.steve_linux.photograin.model.ShootingReadings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTest {
    private fun kinds(facts: PhotoFacts, edit: EditState = EditState()) = EditAdvisor.advise(facts, edit).map { it.kind }

    // --- Editor ------------------------------------------------------------------------------

    @Test fun aWellExposedPhotoNeedsNothing() {
        assertEquals(emptyList<AdviceKind>(), kinds(PhotoFacts()))
    }

    @Test fun straightensOnlyAPlausibleLean() {
        assertTrue(AdviceKind.STRAIGHTEN in kinds(PhotoFacts(tilt = 2.1f)))
        assertFalse(AdviceKind.STRAIGHTEN in kinds(PhotoFacts(tilt = 0.2f)))
        assertFalse(AdviceKind.STRAIGHTEN in kinds(PhotoFacts(tilt = 25f)))
        val straightened = EditState(geometry = Geometry(straighten = 1f))
        assertFalse(AdviceKind.STRAIGHTEN in kinds(PhotoFacts(tilt = 2.1f), straightened))
        // The most visible flaw comes first.
        assertEquals(AdviceKind.STRAIGHTEN, EditAdvisor.advise(PhotoFacts(PhotoTraits(meanLuminance = 0.2f), tilt = 3f), EditState()).first().kind)
    }

    @Test fun lightAdviceGoesOnceTheLightIsTouched() {
        val dark = PhotoFacts(PhotoTraits(meanLuminance = 0.18f))
        assertTrue(AdviceKind.BRIGHTEN in kinds(dark))
        assertFalse(AdviceKind.BRIGHTEN in kinds(dark, EditState(Adjustments(exposure = 0.7f))))
        assertTrue(AdviceKind.DARKEN in kinds(PhotoFacts(PhotoTraits(meanLuminance = 0.8f, highLuminance = 0.97f))))
    }

    @Test fun recoversBurntHighlights() {
        val burnt = PhotoFacts(PhotoTraits(clippedHighlights = 0.06f))
        val advice = EditAdvisor.advise(burnt, EditState()).first { it.kind == AdviceKind.HIGHLIGHTS }
        val fixed = EditAdvisor.apply(advice, EditState())!!
        assertTrue(fixed.adjustments.highlights < 0f)
        assertFalse(AdviceKind.HIGHLIGHTS in kinds(burnt, fixed))
    }

    @Test fun flatPhotosGetContrast() {
        val flat = PhotoFacts(PhotoTraits(lowLuminance = 0.2f, highLuminance = 0.6f))
        val advice = EditAdvisor.advise(flat, EditState()).first { it.kind == AdviceKind.CONTRAST }
        val fixed = EditAdvisor.apply(advice, EditState())!!
        assertTrue(fixed.adjustments.contrast > 0f)
        assertFalse(AdviceKind.CONTRAST in kinds(flat, fixed))
    }

    @Test fun whiteBalanceOnlyWhereAutoWhiteBalanceCanFixIt() {
        // A warm photo the auto white balance would cool: shown as a warm cast.
        val warm = EditAdvisor.advise(PhotoFacts(PhotoTraits(warmth = 0.2f), whiteBalanceFix = -0.2f), EditState())
        assertTrue(warm.first { it.kind == AdviceKind.WHITE_BALANCE }.value > 0f)
        assertTrue(AdviceKind.WHITE_BALANCE in kinds(PhotoFacts(whiteBalanceFix = 0.15f)))
        // A blue lake with nothing neutral: the tool finds no correction, so no advice.
        assertFalse(AdviceKind.WHITE_BALANCE in kinds(PhotoFacts(PhotoTraits(warmth = -0.3f))))
        val sunset = PhotoFacts(PhotoTraits(warmth = 0.2f, sky = 0.3f, skyWarm = 0.6f), whiteBalanceFix = -0.2f)
        assertFalse(AdviceKind.WHITE_BALANCE in kinds(sunset))
        assertFalse(AdviceKind.SKY in kinds(sunset))
        assertFalse(AdviceKind.WHITE_BALANCE in kinds(PhotoFacts(whiteBalanceFix = -0.2f), EditState(Adjustments(temperature = -0.2f))))
    }

    @Test fun noiseByIso() {
        assertFalse(kinds(PhotoFacts(iso = 400)).any { it == AdviceKind.NOISE || it == AdviceKind.NOISE_AI })
        assertTrue(AdviceKind.NOISE in kinds(PhotoFacts(iso = 3200)))
        val ai = EditAdvisor.advise(PhotoFacts(iso = 6400, denoiseAvailable = true), EditState()).first()
        assertEquals(AdviceKind.NOISE_AI, ai.kind)
        val denoised = EditAdvisor.apply(ai, EditState())!!
        assertTrue(denoised.adjustments.aiDenoise in 0.35f..0.75f)
        assertTrue(EditAdvisor.noiseStrength(25600f) > EditAdvisor.noiseStrength(1600f))
        assertEquals(emptyList<AdviceKind>(), kinds(PhotoFacts(iso = 6400, denoiseAvailable = true), denoised))
    }

    @Test fun peopleAndSkyUseThePresets() {
        assertTrue(AdviceKind.SUBJECT_LIGHT in kinds(PhotoFacts(PhotoTraits(meanLuminance = 0.3f, faces = 1))))
        assertTrue(AdviceKind.SUBJECT_POP in kinds(PhotoFacts(PhotoTraits(faces = 2))))
        assertFalse(AdviceKind.SUBJECT_POP in kinds(PhotoFacts(PhotoTraits(faces = 2), subjectAvailable = false)))
        assertTrue(AdviceKind.SKY in kinds(PhotoFacts(PhotoTraits(sky = 0.4f))))
        for (kind in listOf(AdviceKind.SKY, AdviceKind.SUBJECT_LIGHT, AdviceKind.SUBJECT_POP)) {
            assertNotNull(io.github.steve_linux.photograin.model.Preset.ALL_BUILT_IN[
                io.github.steve_linux.photograin.model.Preset.builtInId(EditAdvisor.presetKey(kind)!!),
            ])
        }
    }

    @Test fun dismissedAdviceStaysAway() {
        val facts = PhotoFacts(PhotoTraits(meanLuminance = 0.18f), tilt = 2f)
        val left = EditAdvisor.advise(facts, EditState(), setOf(AdviceKind.STRAIGHTEN)).map { it.kind }
        assertEquals(listOf(AdviceKind.BRIGHTEN), left)
    }

    // --- Camera ------------------------------------------------------------------------------

    @Test fun rollFromGravity() {
        assertEquals(0f, ShootingAdvisor.roll(0f, 9.8f, 0f)!!, 1e-3f)
        // Top turned to the left: gravity's reaction leans toward +x.
        assertEquals(90f, ShootingAdvisor.roll(9.8f, 0f, 0f)!!, 1e-3f)
        assertNull(ShootingAdvisor.roll(0.5f, 0.5f, 9.8f))
        assertEquals(3f, ShootingAdvisor.tilt(93f), 1e-3f)
        assertEquals(-2f, ShootingAdvisor.tilt(-2f), 1e-3f)
        assertEquals(1f, ShootingAdvisor.tilt(-179f), 1e-3f)
    }

    @Test fun tonesFromHistogram() {
        val r = IntArray(256)
        val g = IntArray(256)
        val b = IntArray(256)
        r[255] = 10; g[255] = 10; b[255] = 10
        r[128] = 90; g[128] = 90; b[128] = 90
        val tones = FrameTones.of(r, g, b)
        assertEquals(0.1f, tones.clippedHighlights, 1e-4f)
        assertEquals(0f, tones.clippedShadows, 1e-4f)
        assertTrue(tones.mean in 0.5f..0.6f)
    }

    @Test fun cameraHints() {
        fun top(r: ShootingReadings) = ShootingAdvisor.hints(r).firstOrNull()
        assertNull(top(ShootingReadings(tilt = 0.5f, tones = FrameTones())))
        assertEquals(ShootingHintKind.TILT, top(ShootingReadings(tilt = 4f))?.kind)
        val burnt = top(ShootingReadings(tones = FrameTones(clippedHighlights = 0.1f)))!!
        assertEquals(ShootingAction.EV_DOWN, burnt.action)
        assertNull(top(ShootingReadings(tones = FrameTones(clippedHighlights = 0.1f), manualExposure = true)))
        assertEquals(ShootingHintKind.BACKLIT_FACE, top(ShootingReadings(tones = FrameTones(clippedHighlights = 0.1f), faces = listOf(FaceBox(0.3f, 0.4f, 0.2f))))?.kind)
        assertEquals(ShootingHintKind.SHAKE, top(ShootingReadings(tilt = 4f, exposureNs = 100_000_000L, motion = 0.3f))?.kind)
        assertNull(top(ShootingReadings(exposureNs = 100_000_000L, motion = 0.01f)))
        assertEquals(ShootingHintKind.FACE_AT_EDGE, top(ShootingReadings(faces = listOf(FaceBox(0.05f, 0.5f, 0.1f))))?.kind)
        assertEquals(ShootingHintKind.CENTERED_SUBJECT, top(ShootingReadings(faces = listOf(FaceBox(0.5f, 0.52f, 0.1f))))?.kind)
        assertEquals(ShootingAction.RAW, top(ShootingReadings(iso = 6400, rawAvailable = true))?.action)
    }

    @Test fun coachWaitsHoldsAndForgets() {
        val coach = ShootingCoach(settleMs = 800, holdMs = 2500)
        val tilted = ShootingReadings(tilt = 4f)
        assertNull(coach.update(tilted, 0))
        assertNull(coach.update(tilted, 500))
        assertEquals(ShootingHintKind.TILT, coach.update(tilted, 900)?.kind)
        // Level again: the hint stays a moment to be read, then goes.
        assertNotNull(coach.update(ShootingReadings(), 1500))
        assertNull(coach.update(ShootingReadings(), 3500))
        // A brief lean does not bring it back.
        coach.update(tilted, 4000)
        assertNull(coach.update(ShootingReadings(), 4300))
        coach.dismiss(ShootingHintKind.TILT)
        assertNull(coach.update(tilted, 5000))
        assertNull(coach.update(tilted, 7000))
    }

    // --- Chat --------------------------------------------------------------------------------

    @Test fun promptCarriesWhatTheAppKnows() {
        val facts = PhotoFacts(PhotoTraits(meanLuminance = 0.2f, clippedHighlights = 0.03f, faces = 2), tilt = 2.4f, iso = 3200)
        val edit = EditState(Adjustments(exposure = 0.5f, contrast = 0.2f))
        val prompt = AssistantPrompt.system(facts, edit, EditAdvisor.advise(facts, edit), "Italian")
        assertTrue(prompt.contains("answer in Italian"))
        assertTrue(prompt.contains("never mention other apps"))
        assertTrue(prompt.contains("brightness: dark"))
        assertTrue(prompt.contains("faces: 2"))
        assertTrue(prompt.contains("ISO: 3200 (noisy)"))
        assertTrue(prompt.contains("horizon tilted by 2.4 degrees"))
        assertTrue(prompt.contains("exposure +0.5 EV, contrast +20"))
        assertTrue(prompt.contains("straighten"))
        val plain = AssistantPrompt.system(null, EditState(), emptyList(), "English")
        assertTrue(plain.contains("not edited yet"))
        assertFalse(plain.contains("Measured"))
        assertEquals("Italian", AssistantPrompt.languageName(java.util.Locale.ITALIAN))
    }

    @Test fun readsTheModelsActions() {
        val actions = AssistantActions.parse("exposure more\nsky exposure much less\ntemperature more\nbackground blur much more\npreset vivid\nmood more\nexposure +0.3\nnone")
        assertEquals(5, actions.size)
        assertEquals(0.3f, actions[0].change, 1e-4f)
        assertEquals(ActionTarget.SKY, actions[1].target)
        assertEquals(-0.6f, actions[1].change, 1e-4f)
        assertEquals(0.15f, actions[2].change, 1e-4f)
        assertEquals(0.3f, actions[3].change, 1e-4f)
        assertEquals("vivid", actions[4].preset)
        assertEquals(emptyList<Any>(), AssistantActions.parse("none"))
        // A slider moves once, as its first line says.
        val twice = AssistantActions.parse("contrast much more\ncontrast much less\nsky contrast less")
        assertEquals(2, twice.size)
        assertEquals(0.3f, twice[0].change, 1e-4f)
    }

    @Test fun makesTheModelsActions() {
        val start = EditState(Adjustments(temperature = 0.1f, contrast = 0.95f))
        val actions = AssistantActions.parse("exposure much more\ntemperature more\nsky exposure less\nsky contrast more\nbackground blur much more\ncontrast much more")
        val edit = AssistantActions.apply(start, actions, "Assistant")
        assertEquals(0.6f, edit.adjustments.exposure, 1e-4f)
        assertEquals(0.25f, edit.adjustments.temperature, 1e-4f)
        // One sky mask for both of its actions, and one for the background.
        assertEquals(2, edit.masks.size)
        assertEquals(-0.3f, edit.masks[0].exposure, 1e-4f)
        assertEquals(0.15f, edit.masks[0].contrast, 1e-4f)
        assertTrue(edit.masks[1].mask.invert)
        assertEquals(0.3f, edit.masks[1].blur, 1e-4f)
        assertEquals(1f, edit.adjustments.contrast, 1e-4f)
        // Applied again, an existing mask is moved further, not added.
        val again = AssistantActions.apply(edit, AssistantActions.parse("sky exposure less"), "Assistant")
        assertEquals(2, again.masks.size)
        assertEquals(-0.6f, again.masks[0].exposure, 1e-4f)
    }

    @Test fun grammarNamesEveryAction() {
        val g = AssistantActions.GRAMMAR
        for (word in AssistantActions.GLOBAL.keys + AssistantActions.MASK + AssistantActions.PRESETS) assertTrue(word, g.contains("\"$word"))
        assertTrue(AssistantActions.request().contains("sky|subject|background"))
        assertTrue(g.contains("\"much less\""))
    }
}
