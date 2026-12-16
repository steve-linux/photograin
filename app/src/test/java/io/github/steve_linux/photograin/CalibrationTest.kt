// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.Calibration
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.EditChanges
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.PanelReset
import io.github.steve_linux.photograin.model.PrimaryShift
import io.github.steve_linux.photograin.model.ToolGroup
import kotlinx.serialization.json.Json
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationTest {
    private val luma = ColorProfile.SRGB.luma

    private fun lumaOf(v: DoubleArray) = v[0] * luma[0] + v[1] * luma[1] + v[2] * luma[2]

    @Test
    fun neutralChangesNothing() {
        assertArrayEquals(DoubleArray(9), Calibration().matrix(luma), 0.0)
        val c = doubleArrayOf(0.7, 0.2, 0.4)
        assertArrayEquals(c, Calibration().apply(c, luma), 1e-12)
    }

    @Test
    fun graysStayGray() {
        val c = Calibration(
            red = PrimaryShift(0.7f, -0.4f),
            green = PrimaryShift(-1f, 1f),
            blue = PrimaryShift(0.3f, 0.5f),
        )
        for (g in listOf(0.1, 0.5, 1.0)) {
            c.apply(doubleArrayOf(g, g, g), luma).forEach { assertEquals(g, it, 1e-9) }
        }
    }

    @Test
    fun redHueLeavesBlueSkyAlone() {
        val sky = doubleArrayOf(0.25, 0.45, 0.85)
        val c = Calibration(red = PrimaryShift(hue = 1f, saturation = 1f))
        assertArrayEquals(sky, c.apply(sky, luma), 1e-12)
        val minus = Calibration(red = PrimaryShift(hue = -1f, saturation = -1f))
        assertArrayEquals(sky, minus.apply(sky, luma), 1e-12)
    }

    @Test
    fun positiveRedHueMovesTowardYellow() {
        val red = Calibration(red = PrimaryShift(hue = 1f)).apply(doubleArrayOf(1.0, 0.0, 0.0), luma)
        assertTrue("green ${red[1]} > blue ${red[2]}", red[1] > red[2])
        val magenta = Calibration(red = PrimaryShift(hue = -1f)).apply(doubleArrayOf(1.0, 0.0, 0.0), luma)
        assertTrue(magenta[2] > magenta[1])
        // A skin tone follows the red primary too.
        val skin = doubleArrayOf(0.6, 0.3, 0.2)
        val warmer = Calibration(red = PrimaryShift(hue = 1f)).apply(skin, luma)
        assertTrue(warmer[1] > skin[1] && warmer[0] < skin[0])
    }

    @Test
    fun positiveBlueHueMovesTowardMagenta() {
        val blue = Calibration(blue = PrimaryShift(hue = 1f)).apply(doubleArrayOf(0.0, 0.0, 1.0), luma)
        assertTrue(blue[0] > blue[1])
    }

    @Test
    fun saturationMovesPrimaryAwayFromGray() {
        fun spread(s: Float): Double {
            val v = Calibration(green = PrimaryShift(saturation = s)).apply(doubleArrayOf(0.1, 0.8, 0.2), luma)
            return v.max() - v.min()
        }
        assertTrue(spread(0.8f) > spread(0f))
        assertTrue(spread(-0.8f) < spread(0f))
    }

    @Test
    fun shadowTintKeepsLuminance() {
        val magenta = Calibration.shadowTintGains(1f, luma).map(Float::toDouble).toDoubleArray()
        assertEquals(1.0, lumaOf(magenta), 1e-6)
        assertTrue(magenta[0] > magenta[1] && magenta[2] > magenta[1])
        val green = Calibration.shadowTintGains(-1f, luma)
        assertTrue(green[1] > green[0])
    }

    @Test
    fun belongsToColorPanelAndHistory() {
        val edit = EditState(adjustments = Adjustments(calibration = Calibration(shadowTint = 0.3f)))
        assertTrue(ToolGroup.COLOR in EditedTools.of(edit))
        assertEquals(listOf(EditChanges.Area.CALIBRATION), EditChanges.between(EditState(), edit).areas)
        assertTrue(PanelReset.panel(edit, ToolGroup.COLOR).adjustments.calibration.isNeutral)
    }

    @Test
    fun oldRecipesDecodeWithoutCalibration() {
        val json = Json { ignoreUnknownKeys = true }
        val a = json.decodeFromString(Adjustments.serializer(), """{"exposure":0.5}""")
        assertTrue(a.calibration.isNeutral)
        val round = json.decodeFromString(Adjustments.serializer(),
            json.encodeToString(Adjustments.serializer(), Adjustments(calibration = Calibration(red = PrimaryShift(0.2f, 0.1f)))))
        assertEquals(PrimaryShift(0.2f, 0.1f), round.calibration.red)
    }
}
