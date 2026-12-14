// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.UnsharpMask
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnsharpMaskTest {
    /** A [w] x [h] opaque gray image whose value is [value] (x, y). */
    private fun image(w: Int, h: Int, alpha: Float = 255f, value: (Int, Int) -> Float): FloatArray {
        val px = FloatArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * w + x) * 4
            val v = value(x, y)
            px[i] = v; px[i + 1] = v; px[i + 2] = v; px[i + 3] = alpha
        }
        return px
    }

    @Test
    fun flatAreasDoNotChange() {
        val px = image(20, 20) { _, _ -> 120f }
        val before = px.copyOf()
        UnsharpMask.apply(px, 20, 20, 1f, 1.5f, 255f)
        assertArrayEquals(before, px, 0f)
    }

    @Test
    fun edgesGetMoreContrast() {
        val px = image(20, 10) { x, _ -> if (x < 10) 80f else 160f }
        UnsharpMask.apply(px, 20, 10, 1f, 1f, 255f)
        val dark = px[(5 * 20 + 9) * 4]
        val light = px[(5 * 20 + 10) * 4]
        assertTrue("dark side darker: $dark", dark < 80f)
        assertTrue("light side lighter: $light", light > 160f)
        // Far from the edge nothing moves.
        assertEquals(80f, px[(5 * 20 + 1) * 4], 0.01f)
        assertEquals(160f, px[(5 * 20 + 18) * 4], 0.01f)
    }

    @Test
    fun grayStaysGray() {
        val px = image(16, 16) { x, y -> if ((x / 4 + y / 4) % 2 == 0) 50f else 200f }
        UnsharpMask.apply(px, 16, 16, 0.8f, 1.2f, 255f)
        for (i in 0 until 16 * 16) {
            assertEquals(px[i * 4], px[i * 4 + 1], 0.001f)
            assertEquals(px[i * 4], px[i * 4 + 2], 0.001f)
        }
    }

    @Test
    fun onlyTheAskedRowsChange() {
        val w = 12
        val px = image(w, 12) { x, _ -> if (x < 6) 30f else 220f }
        val before = px.copyOf()
        UnsharpMask.apply(px, w, 12, 1f, 1f, 255f, first = 4, last = 8)
        for (y in 0 until 12) {
            val changed = (0 until w * 4).any { px[y * w * 4 + it] != before[y * w * 4 + it] }
            assertEquals("row $y", y in 4 until 8, changed)
        }
    }

    @Test
    fun valuesStayInRangeAndAlphaIsKept() {
        // Half-transparent premultiplied pixels: colors may not pass their alpha.
        val px = image(10, 10, alpha = 0.5f) { x, _ -> if (x < 5) 0f else 0.5f }
        UnsharpMask.apply(px, 10, 10, 1f, 3f, 1f)
        for (i in 0 until 100) {
            for (c in 0 until 3) assertTrue(px[i * 4 + c] in 0f..0.5f)
            assertEquals(0.5f, px[i * 4 + 3], 0f)
        }
        // Fully transparent pixels next to opaque ones stay empty.
        val cut = image(6, 6, alpha = 1f) { _, _ -> 0.8f }
        for (y in 0 until 6) for (x in 0 until 3) for (c in 0 until 4) cut[(y * 6 + x) * 4 + c] = 0f
        UnsharpMask.apply(cut, 6, 6, 1f, 3f, 1f)
        for (y in 0 until 6) for (x in 0 until 3) for (c in 0 until 4) assertEquals(0f, cut[(y * 6 + x) * 4 + c], 0f)
    }

    @Test
    fun smallDifferencesAreLeftAlone() {
        // A step of 1 in 255 is under the threshold: noise and smooth gradients are not sharpened.
        val px = image(20, 4) { x, _ -> if (x < 10) 100f else 101f }
        val before = px.copyOf()
        UnsharpMask.apply(px, 20, 4, 1f, 2f, 255f)
        assertArrayEquals(before, px, 0f)
    }

    @Test
    fun kernelIsNormalized() {
        for (sigma in listOf(0.5f, 0.9f, 1.2f, 3f)) {
            assertEquals(1f, UnsharpMask.kernel(sigma).sum(), 1e-5f)
        }
        assertTrue(UnsharpMask.margin(1.2f) >= UnsharpMask.kernel(1.2f).size / 2)
    }
}
