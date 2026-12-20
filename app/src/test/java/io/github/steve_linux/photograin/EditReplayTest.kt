// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.model.EditReplay.Caption
import io.github.steve_linux.photograin.model.EditReplay.Step
import org.junit.Assert.*
import org.junit.Test

class EditReplayTest {
    private val full = EditState(
        adjustments = Adjustments(
            exposure = 0.5f, curves = Curves(), hdr = true,
            temperature = 0.2f, hsl = Hsl(saturation = List(8) { 0.1f }), pointColors = emptyList(),
            sharpness = 0.4f, aiDenoise = 0.6f,
            clarity = 0.3f, vignette = -0.2f, halation = 0.4f,
            profile = Profile(id = "vivid"),
        ),
        geometry = Geometry(straighten = 2f),
        masks = listOf(LocalAdjustment(mask = Mask(MaskType.FULL), exposure = 0.3f)),
        correctLens = true,
        frame = Frame(style = FrameStyle.entries.last()),
    )

    @Test fun aPhotoWithoutEditsHasNothingToShow() {
        assertEquals(1, EditReplay.stages(EditState()).size)
        // A crop alone is kept from the start, so it is no step either.
        assertEquals(1, EditReplay.stages(EditState(geometry = Geometry(straighten = 3f))).size)
    }

    @Test fun stepsBuildUpToTheFinishedEdit() {
        val stages = EditReplay.stages(full)
        assertNull(stages.first().step)
        assertEquals(full.geometry, stages.first().edit.geometry)
        assertEquals(full.frame, stages.first().edit.frame)
        assertEquals(Adjustments(), stages.first().edit.adjustments)
        assertEquals(
            listOf(Step.OPTICS, Step.PROFILE, Step.LIGHT, Step.COLOR, Step.DETAIL, Step.EFFECTS, Step.MASKS),
            stages.drop(1).map { it.step },
        )
        // The video ends on the edit as saved, but for the AI noise reduction it leaves out.
        assertEquals(full.copy(adjustments = full.adjustments.copy(aiDenoise = 0f)), stages.last().edit)
    }

    @Test fun eachStepAddsOnlyItsOwnPanel() {
        val stages = EditReplay.stages(full)
        val light = stages.single { it.step == Step.LIGHT }.edit.adjustments
        assertEquals(0.5f, light.exposure, 0f)
        assertTrue(light.hdr)
        assertEquals(0f, light.temperature, 0f)
        val color = stages.single { it.step == Step.COLOR }.edit.adjustments
        assertEquals(0.2f, color.temperature, 0f)
        assertEquals(0f, color.sharpness, 0f)
        val effects = stages.single { it.step == Step.EFFECTS }.edit.adjustments
        assertEquals(0.3f, effects.clarity, 0f)
        assertEquals(0.4f, effects.halation, 0f)
        assertTrue(stages.single { it.step == Step.EFFECTS }.edit.masks.isEmpty())
    }

    @Test fun everyAdjustmentHasAStep() {
        // Each slider set away from its default, alone: the steps must bring it back.
        for (spec in Params.all) {
            if (spec.id == "aiDenoise") continue
            val value = if (spec.default == spec.max) spec.min else spec.max
            val edit = EditState(adjustments = spec.set(Adjustments(), value))
            assertEquals(spec.id, edit, EditReplay.stages(edit).last().edit)
        }
    }

    @Test fun framesShowEveryStageInOrder() {
        val stages = EditReplay.stages(full)
        val frames = EditReplay.frames(stages)
        assertEquals(Caption.ORIGINAL, frames.first().caption)
        assertEquals(0, frames.first().from)
        // Each stage fades in from the one before it, in order.
        val fades = frames.filter { it.from != it.to }.map { it.from to it.to }.distinct()
        assertEquals(stages.indices.drop(1).map { it - 1 to it }, fades)
        assertTrue(frames.all { it.mix in 0f..1f })
        assertTrue(frames.any { it.caption == Caption.RESULT && it.from == stages.lastIndex })
        // It ends on the before/after split in the middle.
        assertEquals(Caption.BEFORE_AFTER, frames.last().caption)
        assertEquals(0.5f, frames.last().split, 1e-6f)
        // Short enough for a reel or a story.
        val seconds = frames.size / EditReplay.FPS.toFloat()
        assertTrue("$seconds s", seconds in 5f..15f)
    }

    @Test fun videoKeepsThePhotoShapeInFullHd() {
        val portrait = EditReplay.videoSize(3000, 4000)
        assertEquals(EditReplay.LONG_EDGE, portrait.height)
        assertEquals(0, portrait.width % 16)
        assertEquals(0.75, portrait.width / portrait.height.toDouble(), 0.01)
        val wide = EditReplay.videoSize(6000, 2000)
        assertEquals(EditReplay.LONG_EDGE, wide.width)
        assertEquals(0, wide.height % 16)
    }
}
