// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Blemishes
import io.github.steve_linux.photograin.model.Retouch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.random.Random

class BlemishesTest {
    private val w = 400
    private val h = 300

    /** Skin tone with pores (fine noise in brightness and a little in color), as ARGB. */
    private fun skinPicture(seed: Int = 7): IntArray {
        val random = Random(seed)
        fun tint() = random.nextDouble(-2.0, 2.0)
        return IntArray(w * h) {
            val n = random.nextDouble(-4.0, 4.0)
            argb(214 + n + tint(), 168 + n + tint(), 140 + n + tint())
        }
    }

    private fun argb(r: Double, g: Double, b: Double): Int {
        fun c(v: Double) = v.roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (c(r) shl 16) or (c(g) shl 8) or c(b)
    }

    /** A soft round blot at ([cx], [cy]) of [radius] pixels that adds [dr], [dg], [db] at its middle. */
    private fun blot(pixels: IntArray, cx: Int, cy: Int, radius: Double, dr: Double, dg: Double, db: Double) {
        val reach = (radius * 2).toInt() + 1
        for (y in cy - reach..cy + reach) for (x in cx - reach..cx + reach) {
            val d2 = ((x - cx) * (x - cx) + (y - cy) * (y - cy)).toDouble()
            val a = exp(-d2 / (radius * radius))
            val c = pixels[y * w + x]
            pixels[y * w + x] = argb(
                ((c shr 16) and 0xFF) + dr * a,
                ((c shr 8) and 0xFF) + dg * a,
                (c and 0xFF) + db * a,
            )
        }
    }

    /** Skin in the box from ([l], [t]) to ([r], [b]), nothing elsewhere. */
    private fun skinMask(l: Int = 60, t: Int = 40, r: Int = 340, b: Int = 260): ByteArray {
        val mask = ByteArray(w * h)
        for (y in t..b) for (x in l..r) mask[y * w + x] = -1
        return mask
    }

    private fun near(found: List<io.github.steve_linux.photograin.model.Distractions.Speck>, x: Int, y: Int) =
        found.any { abs(it.x * w - x) < 4 && abs(it.y * h - y) < 4 }

    @Test
    fun aRedPimpleAndADarkSpotOnTheSkinAreFound() {
        val pixels = skinPicture()
        blot(pixels, 150, 120, 3.5, 30.0, -25.0, -20.0) // a pimple: redder
        blot(pixels, 250, 180, 3.0, -40.0, -40.0, -35.0) // a spot: darker
        val found = Blemishes.find(pixels, skinMask(), w, h, 0.5f)
        assertTrue("pimple in $found", near(found, 150, 120))
        assertTrue("spot in $found", near(found, 250, 180))
        assertEquals(2, found.size)
        for (speck in found) assertTrue(speck.radius * w > 3)
    }

    @Test
    fun clearSkinHasNoBlemishes() {
        for (seed in 1..3) assertTrue(Blemishes.find(skinPicture(seed), skinMask(), w, h, 0.5f).isEmpty())
    }

    @Test
    fun blotsOutsideTheSkinAreLeftAlone() {
        val pixels = skinPicture()
        blot(pixels, 30, 150, 3.0, -40.0, -40.0, -35.0)
        blot(pixels, 370, 150, 3.5, 30.0, -25.0, -20.0)
        assertTrue(Blemishes.find(pixels, skinMask(), w, h, 1f).isEmpty())
    }

    @Test
    fun aBlackHoleIsNotABlemish() {
        // A nostril or a pupil: much darker than any mark on the skin.
        val pixels = skinPicture()
        blot(pixels, 200, 150, 4.0, -200.0, -170.0, -140.0)
        assertTrue(Blemishes.find(pixels, skinMask(), w, h, 1f).isEmpty())
    }

    @Test
    fun aCreaseIsNotABlemish() {
        val pixels = skinPicture()
        for (x in 120..280) for (y in 149..151) {
            val c = pixels[y * w + x]
            pixels[y * w + x] = argb(((c shr 16) and 0xFF) - 35.0, ((c shr 8) and 0xFF) - 35.0, (c and 0xFF) - 30.0)
        }
        assertTrue(Blemishes.find(pixels, skinMask(), w, h, 0.5f).isEmpty())
    }

    @Test
    fun higherSensitivityFindsFainterBlemishes() {
        val pixels = skinPicture()
        blot(pixels, 200, 150, 3.5, 8.0, -5.0, -4.0)
        assertTrue(Blemishes.find(pixels, skinMask(), w, h, 0f).isEmpty())
        assertTrue(near(Blemishes.find(pixels, skinMask(), w, h, 1f), 200, 150))
    }

    @Test
    fun theStrongestComeFirstUpToTheLimit() {
        val pixels = skinPicture()
        blot(pixels, 120, 100, 3.0, -20.0, -20.0, -18.0)
        blot(pixels, 200, 150, 3.0, -45.0, -45.0, -40.0)
        blot(pixels, 280, 200, 3.0, -30.0, -30.0, -27.0)
        val found = Blemishes.find(pixels, skinMask(), w, h, 0.5f, limit = 2)
        assertEquals(2, found.size)
        assertTrue(near(listOf(found[0]), 200, 150))
    }

    @Test
    fun noSkinNoWork() {
        assertTrue(Blemishes.find(skinPicture(), ByteArray(w * h), w, h, 1f).isEmpty())
    }

    @Test
    fun skinIsFaceAndBodyWithoutTheFeatures() {
        val face = ByteArray(w * h)
        val body = ByteArray(w * h)
        val eye = ByteArray(w * h)
        for (y in 0 until 100) for (x in 0 until w) face[y * w + x] = -1
        for (y in 200 until h) for (x in 0 until w) body[y * w + x] = 100
        for (y in 40..50) for (x in 100..120) eye[y * w + x] = -1
        val skin = Blemishes.skin(face, body, listOf(eye), w, h, grow = 5)
        fun at(x: Int, y: Int) = skin[y * w + x].toInt() and 0xFF
        assertEquals(255, at(300, 50))
        assertEquals(100, at(300, 250))
        assertEquals(0, at(300, 150))
        // The eye and a margin around it are taken out.
        assertEquals(0, at(110, 45))
        assertEquals(0, at(124, 45))
        assertEquals(255, at(130, 45))
    }

    @Test
    fun sourcesStayOnTheSkin() {
        val skin = skinMask(l = 0, t = 0, r = 199, b = h - 1)
        assertTrue(Blemishes.onSkin(skin, w, h, 100.0, 150.0, 10.0))
        assertFalse(Blemishes.onSkin(skin, w, h, 195.0, 150.0, 10.0))
        // Plain picture: every candidate looks the same, so only the skin decides.
        val (sx, _) = Retouch.findSource(w, h, 190.0, 150.0, 8.0, true, accept = { x, y -> Blemishes.onSkin(skin, w, h, x, y, 8.0) }) { _, _ ->
            floatArrayOf(200f, 160f, 140f)
        }
        assertTrue("source at $sx", sx + 8 < 200)
    }
}
