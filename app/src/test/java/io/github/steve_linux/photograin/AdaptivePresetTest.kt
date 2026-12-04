// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.PresetStore
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.BrushStroke
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.Mask
import io.github.steve_linux.photograin.model.MaskOperation
import io.github.steve_linux.photograin.model.MaskPart
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PresetTarget
import io.github.steve_linux.photograin.model.SceneRegion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AdaptivePresetTest {
    @get:Rule val temp = TemporaryFolder()

    private fun builtIn(key: String) = Preset.ADAPTIVE.first { it.builtIn == key }

    @Test fun adaptivePresetAddsItsMaskAndKeepsTheAdjustments() {
        val edit = EditState(adjustments = Adjustments(exposure = 0.7f, contrast = 0.2f))
        val applied = builtIn("sky_blue").applyTo(edit, "Deep blue sky")
        assertEquals(edit.adjustments, applied.adjustments)
        assertEquals(1, applied.masks.size)
        assertEquals(MaskType.SKY, applied.masks[0].mask.type)
        assertEquals("Deep blue sky", applied.masks[0].name)
        assertTrue(builtIn("sky_blue").isApplied(applied))
        assertFalse(builtIn("sky_dramatic").isApplied(applied))
    }

    @Test fun applyingTwiceDoesNotDuplicateAndRemoveTakesItOff() {
        val preset = builtIn("background_blur")
        val once = preset.applyTo(EditState(), "x")
        assertEquals(once, preset.applyTo(once, "x"))
        assertEquals(EditState(), preset.removeFrom(once))
    }

    @Test fun anEditedMaskIsNoLongerThePresetsAndStays() {
        val preset = builtIn("subject_pop")
        val applied = preset.applyTo(EditState(), "x")
        val edited = applied.copy(masks = applied.masks.map { it.copy(exposure = 1f) })
        assertFalse(preset.isApplied(edited))
        assertEquals(edited, preset.removeFrom(edited))
    }

    @Test fun masksStopAtTheLimit() {
        val full = EditState(masks = List(LocalAdjustment.MAX) { LocalAdjustment(exposure = it.toFloat()) })
        val preset = builtIn("sky_sunset")
        assertEquals(1, preset.missingRoom(full))
        assertEquals(full, preset.applyTo(full, "x"))
        assertEquals(0, preset.missingRoom(EditState()))
    }

    @Test fun aCutoutYieldsToTheOneThePhotoHas() {
        val cut = LocalAdjustment(mask = Mask(MaskType.SUBJECT), background = Background.TRANSPARENT)
        val preset = Preset("p", masks = listOf(cut.copy(exposure = 0.3f)), global = false)
        val applied = preset.applyTo(EditState(masks = listOf(cut)), "x")
        assertEquals(1, applied.masks.count { it.background != Background.KEEP })
    }

    @Test fun globalPresetWithMasksSetsBoth() {
        val preset = Preset("p", adjustments = Adjustments(vibrance = 0.4f), masks = listOf(LocalAdjustment(mask = Mask(MaskType.SKY))))
        val applied = preset.applyTo(EditState(adjustments = Adjustments(sharpness = 0.5f)), "x")
        assertEquals(0.4f, applied.adjustments.vibrance)
        assertEquals(0.5f, applied.adjustments.sharpness)
        assertEquals(1, applied.masks.size)
        assertTrue(preset.isApplied(applied))
    }

    @Test fun onlyMasksFoundAgainOnOtherPhotosAdapt() {
        val stroke = BrushStroke(listOf(0.1f, 0.1f), 0.05f)
        val sky = LocalAdjustment(mask = Mask(MaskType.SKY, strokes = listOf(stroke)), exposure = -0.4f, name = "Sky", enabled = false)
        val adapted = Preset.adaptable(sky)
        assertNotNull(adapted)
        assertTrue(adapted!!.mask.strokes.isEmpty())
        assertTrue(adapted.enabled)
        assertEquals(-0.4f, adapted.exposure)

        assertNull(Preset.adaptable(LocalAdjustment(mask = Mask(MaskType.RADIAL))))
        assertNull(Preset.adaptable(LocalAdjustment(mask = Mask(MaskType.BRUSH))))
        assertNull(Preset.adaptable(LocalAdjustment(mask = Mask(MaskType.SUBJECT, points = listOf(0.5f, 0.5f, 1f)))))

        // A subject minus a gradient keeps the subject; minus the people keeps both.
        val mixed = LocalAdjustment(
            mask = Mask(
                MaskType.SUBJECT,
                parts = listOf(
                    MaskPart(Mask(MaskType.LINEAR), MaskOperation.SUBTRACT),
                    MaskPart(Mask(MaskType.PEOPLE, region = SceneRegion.HAIR), MaskOperation.SUBTRACT),
                ),
            ),
        )
        val parts = Preset.adaptable(mixed)!!.mask.parts
        assertEquals(1, parts.size)
        assertEquals(MaskType.PEOPLE, parts[0].mask.type)
    }

    @Test fun builtInsAreGroupedByWhatTheyChange() {
        assertEquals(PresetTarget.BACKGROUND, builtIn("background_dark").target)
        assertEquals(PresetTarget.SUBJECT, builtIn("subject_pop").target)
        assertEquals(PresetTarget.PEOPLE, builtIn("skin_smooth").target)
        assertEquals(PresetTarget.LANDSCAPE, builtIn("water_clear").target)
        assertTrue(Preset.ADAPTIVE.all { it.adaptive && !it.global })
        assertTrue(Preset.BUILT_IN.none { it.adaptive })
        // Ids are unique across both lists.
        assertEquals(Preset.BUILT_IN.size + Preset.ADAPTIVE.size, Preset.ALL_BUILT_IN.size)
        // Every built-in adaptive mask adapts as it is.
        for (p in Preset.ADAPTIVE) for (m in p.masks) assertEquals(m, Preset.adaptable(m))
    }

    @Test fun adaptivePresetsSurviveTheStoreAndOldFilesStillLoad() {
        val file = File(temp.root, "presets.json")
        val store = PresetStore(file)
        val saved = store.save(builtIn("eyes_bright").copy(name = "Eyes"))
        val loaded = PresetStore(file).load().single()
        assertEquals(saved, loaded)
        assertFalse(loaded.global)
        assertEquals(MaskType.PEOPLE, loaded.masks.single().mask.type)

        // A file written before adaptive presets: no masks, global.
        file.writeText("""[{"id":"a","name":"Old","adjustments":{"exposure":0.5}}]""")
        val old = PresetStore(file).load().single()
        assertTrue(old.global)
        assertTrue(old.masks.isEmpty())
        assertEquals(0.5f, old.adjustments.exposure)
    }
}
