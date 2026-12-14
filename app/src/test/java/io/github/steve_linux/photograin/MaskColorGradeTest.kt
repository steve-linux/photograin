// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.ColorGrade
import io.github.steve_linux.photograin.model.EditChanges
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.GradeTone
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.Mask
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.TonalRange
import io.github.steve_linux.photograin.render.ShaderParams
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskColorGradeTest {
    private val teal = ColorGrade(balance = -0.4f)
        .withTone(TonalRange.SHADOWS, GradeTone(hue = 180f, intensity = 0.5f, luminance = -0.1f))
        .withTone(TonalRange.HIGHLIGHTS, GradeTone(hue = 36f, intensity = 0.25f))

    @Test
    fun masksSavedBeforeGradingHaveNoneAndGradedMasksRoundTrip() {
        val old = requireNotNull(EditState.fromJson(
            """{"version":1,"edit":{"masks":[{"mask":{"type":"RADIAL"},"exposure":0.5}]}}""",
        ))
        assertTrue(old.masks.single().colorGrade.isNeutral)
        val graded = old.copy(masks = listOf(old.masks.single().copy(colorGrade = teal)))
        assertEquals(graded, EditState.fromJson(graded.toJson()))
    }

    @Test
    fun gradingIsPackedAtTheMaskIndexWithHueInTurns() {
        val masks = listOf(
            LocalAdjustment(Mask(MaskType.LINEAR)),
            LocalAdjustment(Mask(MaskType.RADIAL), colorGrade = teal),
        )
        val u = ShaderParams.maskUniforms(masks)
        assertArrayEquals(FloatArray(12), u.grade.copyOfRange(0, 12), 0f)
        // Shadows and the balance, midtones, highlights: one vec4 each.
        assertArrayEquals(
            floatArrayOf(0.5f, 0.5f, -0.1f, -0.4f, 0f, 0f, 0f, 0f, 0.1f, 0.25f, 0f, 0f),
            u.grade.copyOfRange(12, 24), 1e-6f,
        )
        assertEquals(LocalAdjustment.MAX * 12, u.grade.size)
    }

    @Test
    fun theGlobalAndMaskGradingShareOnePacking() {
        val packed = ShaderParams.maskUniforms(listOf(LocalAdjustment(colorGrade = teal))).grade
        val global = ShaderParams.gradeUniform(teal)
        for (t in 0 until 3) {
            assertArrayEquals(global.copyOfRange(t * 3, t * 3 + 3), packed.copyOfRange(t * 4, t * 4 + 3), 0f)
        }
        val wild = ColorGrade().withTone(TonalRange.MIDTONES, GradeTone(hue = 400f, intensity = 2f, luminance = -3f))
        assertArrayEquals(floatArrayOf(1f, 1f, -1f), ShaderParams.gradeUniform(wild).copyOfRange(3, 6), 0f)
    }

    @Test
    fun aDisabledMaskDoesNotGrade() {
        val u = ShaderParams.maskUniforms(listOf(LocalAdjustment(colorGrade = teal, enabled = false)))
        assertArrayEquals(FloatArray(12), u.grade.copyOfRange(0, 12), 0f)
    }

    @Test
    fun gradingAMaskIsAMaskChangeNotAGlobalGradingOne() {
        val before = EditState().copy(masks = listOf(LocalAdjustment()))
        val after = before.copy(masks = listOf(LocalAdjustment(colorGrade = teal)))
        val areas = EditChanges.between(before, after).areas
        assertTrue(EditChanges.Area.MASKS in areas)
        assertFalse(EditChanges.Area.GRADING in areas)
    }
}
