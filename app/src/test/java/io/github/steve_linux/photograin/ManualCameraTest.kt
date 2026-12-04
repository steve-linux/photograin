// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.ManualCamera
import io.github.steve_linux.photograin.model.ManualSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualCameraTest {
    @Test
    fun sliderIsLogarithmicAndRoundTrips() {
        assertEquals(0f, ManualCamera.toSlider(100.0, 100.0, 3200.0), 1e-6f)
        assertEquals(1f, ManualCamera.toSlider(3200.0, 100.0, 3200.0), 1e-6f)
        // 400 is two stops above 100 out of five.
        assertEquals(0.4f, ManualCamera.toSlider(400.0, 100.0, 3200.0), 1e-5f)
        assertEquals(400.0, ManualCamera.fromSlider(0.4f, 100.0, 3200.0), 1e-3)
        // Out of range values are clamped.
        assertEquals(0f, ManualCamera.toSlider(10.0, 100.0, 3200.0), 0f)
    }

    @Test
    fun isoRoundsLikeCameras() {
        assertEquals(125, ManualCamera.roundIso(123.4, 50, 6400))
        assertEquals(640, ManualCamera.roundIso(637.0, 50, 6400))
        assertEquals(1250, ManualCamera.roundIso(1262.0, 50, 6400))
        assertEquals(6400, ManualCamera.roundIso(9000.0, 50, 6400))
    }

    @Test
    fun exposureSnapsToShutterSpeeds() {
        assertEquals(1_000_000_000L / 250, ManualCamera.snapExposure(1e9 / 240, 10_000, 1_000_000_000))
        assertEquals(500_000_000L, ManualCamera.snapExposure(0.52e9, 10_000, 1_000_000_000))
        // Never outside what the sensor takes.
        assertEquals(300_000_000L, ManualCamera.snapExposure(0.9e9, 10_000, 300_000_000))
    }

    @Test
    fun formatsExposureTimes() {
        assertEquals("1/250", ManualCamera.formatExposure(4_000_000))
        assertEquals("1/4", ManualCamera.formatExposure(250_000_000))
        assertEquals("0.5\"", ManualCamera.formatExposure(500_000_000))
        assertEquals("1\"", ManualCamera.formatExposure(1_000_000_000))
        assertEquals("0.4\"", ManualCamera.formatExposure(400_000_000))
    }

    @Test
    fun formatsFocus() {
        assertEquals("∞", ManualCamera.formatFocus(0f))
        assertEquals("2.0 m", ManualCamera.formatFocus(0.5f))
        assertEquals("10 cm", ManualCamera.formatFocus(10f))
    }

    @Test
    fun manualExposureNeedsIsoOrTime() {
        assertFalse(ManualSettings().manualExposure)
        assertTrue(ManualSettings(iso = 400).manualExposure)
        assertTrue(ManualSettings(exposureNs = 1_000_000).manualExposure)
    }
}
