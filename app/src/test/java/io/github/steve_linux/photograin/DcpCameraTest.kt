// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.DcpCamera
import io.github.steve_linux.photograin.model.Mat3
import io.github.steve_linux.photograin.model.RawColor
import io.github.steve_linux.photograin.model.RawWhiteBalance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DcpCameraTest {
    /** A make-believe sensor that sees linear sRGB, times [gains]. */
    private fun sensor(vararg gains: Double) = Mat3.multiply(
        doubleArrayOf(gains[0], 0.0, 0.0, 0.0, gains[1], 0.0, 0.0, 0.0, gains[2]),
        Mat3.inverse(ColorProfile.SRGB.toXyz),
    )

    private val d65 = doubleArrayOf(0.95047, 1.0, 1.08883)
    private val lightA = doubleArrayOf(1.09850, 1.0, 0.35585)

    private fun assertMatrix(expected: DoubleArray, actual: DoubleArray, delta: Double) {
        for (i in 0 until 9) assertEquals("entry $i", expected[i], actual[i], delta)
    }

    @Test
    fun aSensorThatSeesSrgbNeedsNoConversion() {
        val camera = DcpCamera("Test Cam", sensor(1.0, 1.0, 1.0), illuminant1 = 21)
        assertMatrix(Mat3.IDENTITY, camera.srgbFromCamera(doubleArrayOf(1.0, 1.0, 1.0)), 1e-3)
    }

    @Test
    fun forwardMatricesAreUsedWhenPresent() {
        // Forward matrix of the same sensor: white-balanced camera RGB to XYZ D50.
        val toD50 = DcpCamera.bradford(d65, doubleArrayOf(0.96422, 1.0, 0.82521))
        val forward = Mat3.multiply(toD50, ColorProfile.SRGB.toXyz)
        val camera = DcpCamera("Test Cam", sensor(1.0, 1.0, 1.0), forwardMatrix1 = forward, illuminant1 = 21)
        assertMatrix(Mat3.IDENTITY, camera.srgbFromCamera(doubleArrayOf(1.0, 1.0, 1.0)), 2e-3)
    }

    @Test
    fun whiteBalanceBlendsTheTwoCalibrations() {
        val tungsten = sensor(1.2, 1.0, 0.8)
        val daylight = sensor(1.0, 1.0, 1.0)
        val camera = DcpCamera("Test Cam", tungsten, daylight, illuminant1 = 17, illuminant2 = 21)
        // Under daylight the second matrix applies, under tungsten the first.
        val dayNeutral = Mat3.apply(daylight, d65)
        assertEquals(6504.0, camera.temperatureFor(dayNeutral), 80.0)
        assertEquals(0.0, camera.weightFor(camera.temperatureFor(dayNeutral)), 0.03)
        val warmNeutral = Mat3.apply(tungsten, lightA)
        assertEquals(2856.0, camera.temperatureFor(warmNeutral), 60.0)
        assertEquals(1.0, camera.weightFor(camera.temperatureFor(warmNeutral)), 0.03)
        // Halfway in inverse temperature, half of each.
        assertEquals(0.5, camera.weightFor(2 / (1 / 2856.0 + 1 / 6504.0)), 1e-9)
        // Either way white stays white.
        for (n in listOf(dayNeutral, warmNeutral)) {
            val white = Mat3.apply(camera.srgbFromCamera(n), doubleArrayOf(1.0, 1.0, 1.0))
            for (c in 0..2) assertEquals(1.0, white[c], 1e-9)
        }
    }

    @Test
    fun matchesTheCameraByName() {
        val camera = DcpCamera("Canon EOS R5", sensor(1.0, 1.0, 1.0))
        assertTrue(camera.matches("Canon EOS R5"))
        assertTrue(camera.matches("canon eos-r5"))
        assertFalse(camera.matches("Canon EOS R6"))
        assertFalse(camera.matches("Nikon Z 6"))
        assertTrue(DcpCamera(null, sensor(1.0, 1.0, 1.0)).matches("Anything"))
    }

    @Test
    fun theProfileReplacesTheStandardMatrixOnlyForItsCamera() {
        val rgbCam = Mat3.IDENTITY
        val color = RawColor(
            asShot = doubleArrayOf(2.0, 1.0, 1.5), daylight = doubleArrayOf(2.0, 1.0, 1.5), rgbCam = rgbCam,
            presets = emptyMap(), developedIn = ColorProfile.SRGB, camera = "Test Cam",
        )
        assertNull(color.correction(RawWhiteBalance()))
        // A profile whose sensor sees sRGB doubled in red: as shot, only the matrix changes.
        val camera = DcpCamera("Test Cam", sensor(1.0, 1.0, 1.0), illuminant1 = 21)
        val m = color.correction(RawWhiteBalance(), camera)!!
        val white = Mat3.apply(m, doubleArrayOf(1.0, 1.0, 1.0))
        for (c in 0..2) assertEquals(1.0, white[c], 1e-6)
        assertNull(color.withCamera("Other Cam").correction(RawWhiteBalance(), camera))
    }
}

