// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.render.RgbHistogram
import io.github.steve_linux.photograin.render.Vectorscope
import java.nio.ByteBuffer
import kotlin.math.atan2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorscopeTest {
    private fun rgba(vararg colors: Int): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(colors.size / 4 * 4)
        for (c in colors) buffer.put(c.toByte())
        buffer.flip()
        return buffer
    }

    @Test
    fun grayFallsInTheCenterAndCutoutsAreSkipped() {
        val scope = Vectorscope.fromRgba(rgba(
            128, 128, 128, 255,
            0, 0, 0, 255,
            255, 0, 0, 0, // hidden by a cutout
        ))
        assertEquals(2, scope.total)
        assertEquals(2, scope.countAt(0f, 0f))
        assertEquals(2, scope.counts.sum())
    }

    @Test
    fun primariesSitWhereAVideoScopePutsThem() {
        fun degrees(r: Float, g: Float, b: Float): Double {
            val (cb, cr) = Vectorscope.chroma(r, g, b)
            return Math.toDegrees(atan2(cr.toDouble(), cb.toDouble()))
        }
        // Red up and to the left, blue to the right and a little down, green down and to the left.
        assertEquals(103.0, degrees(1f, 0f, 0f), 3.0)
        assertTrue(degrees(0f, 0f, 1f) in -30.0..0.0)
        assertTrue(degrees(0f, 1f, 0f) in -150.0..-120.0)
        // A typical light skin tone lands near the skin line.
        assertEquals(Vectorscope.SKIN_TONE_DEGREES, degrees(0.88f, 0.67f, 0.52f), 15.0)
    }

    @Test
    fun spotsTakeTheirPixelsColorAtFullValue() {
        val scope = Vectorscope.fromRgba(rgba(128, 0, 0, 255))
        val (cb, cr) = Vectorscope.chroma(128 / 255f, 0f, 0f)
        assertEquals(1, scope.countAt(cb, cr))
        val argb = scope.toArgb()
        val spot = argb.single { it != 0 }
        assertEquals(255, spot ushr 24)
        assertEquals(0xFF0000, spot and 0xFFFFFF)
    }

    @Test
    fun histogramCarriesTheScopeOnlyWhenAsked() {
        val pixels = rgba(10, 200, 30, 255)
        assertNull(RgbHistogram.fromRgba(pixels).vectorscope)
        val both = RgbHistogram.fromRgba(pixels, vectorscope = true)
        assertNotNull(both.vectorscope)
        assertEquals(1, both.green[200])
        assertEquals(1, both.vectorscope!!.total)
    }
}
