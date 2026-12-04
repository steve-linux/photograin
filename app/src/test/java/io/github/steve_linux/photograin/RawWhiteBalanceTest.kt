// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.ColorTemperature
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.Mat3
import io.github.steve_linux.photograin.model.PanelReset
import io.github.steve_linux.photograin.model.RawColor
import io.github.steve_linux.photograin.model.RawWhiteBalance
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.model.WbPreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RawWhiteBalanceTest {
    // Values LibRaw reads from a Canon EOS 5D Mark II CR2 (see raw_decoder.cpp colorInfo).
    private val rgbCam = doubleArrayOf(2.068175, -1.320340, 0.252165, -0.038155, 1.365489, -0.327333, 0.035685, -0.378749, 1.343064)
    private val tungsten = doubleArrayOf(1.543799, 1.0, 2.668690)
    private val color = RawColor(
        asShot = doubleArrayOf(2.461914, 1.0, 1.369141),
        daylight = doubleArrayOf(2.573730, 1.0, 1.387478),
        rgbCam = rgbCam,
        presets = mapOf(WbPreset.TUNGSTEN to tungsten),
    )

    @Test
    fun temperatureRoundTripsThroughXy() {
        for (kelvin in listOf(2000.0, 2850.0, 4000.0, 5500.0, 6500.0, 10000.0, 30000.0)) {
            for (tint in listOf(-60.0, 0.0, 40.0)) {
                val (x, y) = ColorTemperature.toXy(kelvin, tint)
                val (k, t) = ColorTemperature.fromXy(x, y)
                assertEquals(kelvin, k, kelvin * 1e-4)
                assertEquals(tint, t, 0.01)
            }
        }
    }

    @Test
    fun d65IsAbout6500Kelvin() {
        val (k, t) = ColorTemperature.fromXy(0.3127, 0.3290)
        assertEquals(6504.0, k, 5.0)
        // D65 sits a little on the magenta side of the Planckian locus.
        assertEquals(10.0, t, 1.0)
    }

    @Test
    fun daylightMultipliersMeanD65() {
        val (k, _) = color.temperatureOf(color.daylight)
        assertEquals(6504.0, k, 5.0)
        val m = color.multipliersFor(k, ColorTemperature.fromXy(0.3127, 0.3290).second)
        for (c in 0..2) assertEquals(color.daylight[c], m[c], 1e-4)
    }

    @Test
    fun asShotChangesNothing() {
        assertNull(color.correction(RawWhiteBalance()))
    }

    @Test
    fun cameraPresetsWinOverStandardLights() {
        val m = color.multipliers(RawWhiteBalance(WbPreset.TUNGSTEN))
        for (c in 0..2) assertEquals(tungsten[c], m[c], 1e-9)
        // No flash preset in the file: Lightroom's 5500 K stands in.
        val (k, _) = color.temperatureOf(color.multipliers(RawWhiteBalance(WbPreset.FLASH)))
        assertEquals(5500.0, k, 1.0)
    }

    @Test
    fun warmerLightMakesThePhotoBluer() {
        val m = color.correction(RawWhiteBalance(WbPreset.CUSTOM, 3000f, 0f))
        val gray = Mat3.apply(m!!, doubleArrayOf(0.2, 0.2, 0.2))
        assertTrue(gray[2] > gray[1] && gray[1] > gray[0])
    }

    @Test
    fun correctionMatchesDevelopingWithOtherMultipliers() {
        // Patches of the Canon file developed as shot, and developed by LibRaw with tungsten multipliers.
        val asShot = doubleArrayOf(0.0077, 0.0103, 0.0395)
        val developed = doubleArrayOf(0.0062, 0.0009, 0.0742)
        val m = color.correction(RawWhiteBalance(WbPreset.TUNGSTEN))!!
        val predicted = Mat3.apply(m, asShot)
        // Up to the brightness LibRaw normalizes differently, and to rounding near zero.
        val scale = 0.89
        for (c in 0..2) assertEquals(developed[c], predicted[c].coerceAtLeast(0.0) * scale, 0.003)
    }

    @Test
    fun pickingAGrayFindsItsLight() {
        val wb = RawWhiteBalance(WbPreset.CUSTOM, 4200f, 12f)
        val m = color.correction(wb)!!
        // A patch that the balance turns gray.
        val patch = Mat3.apply(Mat3.inverse(m), doubleArrayOf(0.3, 0.3, 0.3))
        val found = color.whiteBalanceFor(color.neutralizing(patch)!!, WbPreset.CUSTOM)
        assertEquals(4200f, found.kelvin, 50f)
        assertEquals(12f, found.tint, 1f)
    }

    @Test
    fun unpacksWhatTheNativeProbeWrites() {
        val packed = FloatArray(RawColor.PACKED_SIZE)
        packed[0] = 3f
        floatArrayOf(2.46f, 1f, 1.37f).copyInto(packed, 1)
        floatArrayOf(2.57f, 1f, 1.39f).copyInto(packed, 4)
        rgbCam.map { it.toFloat() }.toFloatArray().copyInto(packed, 7)
        tungsten.map { it.toFloat() }.toFloatArray().copyInto(packed, 16 + 3 * 3)
        val unpacked = RawColor.unpack(packed)!!
        assertEquals(setOf(WbPreset.TUNGSTEN), unpacked.presets.keys)
        // Four-color sensors and cameras without a matrix get no presets.
        assertNull(RawColor.unpack(packed.copyOf().also { it[0] = 4f }))
        val identity = packed.copyOf()
        Mat3.IDENTITY.map { it.toFloat() }.toFloatArray().copyInto(identity, 7)
        assertNull(RawColor.unpack(identity))
    }

    @Test
    fun recipeKeepsTheBalanceAndResetsClearIt() {
        val edit = EditState(adjustments = Adjustments(rawWhiteBalance = RawWhiteBalance(WbPreset.CUSTOM, 4300f, -5f)))
        assertEquals(edit, EditState.fromJson(edit.toJson()))
        assertTrue(ToolGroup.COLOR in EditedTools.of(edit))
        assertEquals(RawWhiteBalance(), PanelReset.panel(edit, ToolGroup.COLOR).adjustments.rawWhiteBalance)
    }
}
