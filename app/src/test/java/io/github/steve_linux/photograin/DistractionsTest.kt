// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Distractions
import io.github.steve_linux.photograin.model.Removal
import io.github.steve_linux.photograin.model.SceneParsing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

class DistractionsTest {
    private fun rect(mask: ByteArray, w: Int, l: Int, t: Int, r: Int, b: Int) {
        for (y in t..b) for (x in l..r) mask[y * w + x] = -1
    }

    @Test
    fun peopleAreTouchingPixelsLargestFirst() {
        val w = 100
        val h = 80
        val mask = ByteArray(w * h)
        rect(mask, w, 10, 10, 19, 49)
        rect(mask, w, 60, 40, 64, 59)
        val people = Distractions.people(mask, w, h)
        assertEquals(2, people.size)
        assertEquals(400, people[0].area)
        assertEquals(10, people[0].left)
        assertEquals(49, people[0].bottom)
        assertEquals(100, people[1].area)
    }

    @Test
    fun theSubjectIsKeptAndPassersByRemoved() {
        val w = 200
        val h = 150
        val mask = ByteArray(w * h)
        rect(mask, w, 80, 20, 129, 149) // the subject: 50 x 130
        rect(mask, w, 10, 60, 15, 79) // two small people behind
        rect(mask, w, 170, 70, 174, 85)
        rect(mask, w, 0, 0, 0, 0) // a stray pixel
        val removable = Distractions.removable(Distractions.people(mask, w, h), w * h)
        assertEquals(2, removable.size)
        assertTrue(removable.none { it.left == 80 })
    }

    @Test
    fun aLonePasserByIsRemoved() {
        val w = 200
        val h = 150
        val mask = ByteArray(w * h)
        rect(mask, w, 150, 80, 157, 105)
        assertEquals(1, Distractions.removable(Distractions.people(mask, w, h), w * h).size)
    }

    @Test
    fun twoPeopleOfTheSameSizeAreBothRemoved() {
        val w = 200
        val h = 150
        val mask = ByteArray(w * h)
        rect(mask, w, 20, 20, 59, 119)
        rect(mask, w, 120, 20, 159, 119)
        assertEquals(2, Distractions.removable(Distractions.people(mask, w, h), w * h).size)
    }

    @Test
    fun strokesCoverThePersonWithRoomAround() {
        val w = 200
        val h = 150
        val mask = ByteArray(w * h)
        rect(mask, w, 40, 30, 59, 109)
        val person = Distractions.people(mask, w, h).single()
        val strokes = Distractions.strokes(person, w, h)
        assertTrue(strokes.isNotEmpty())
        // Drawn on a grid of the same size, the strokes cover every pixel of the person.
        val grid = Removal.raster(strokes, intArrayOf(0, 0, w, h), w, h, w, h, grow = 0.0)
        for (i in person.pixels) assertTrue("pixel $i", (grid[i].toInt() and 0xFF) >= 250)
        // And not much more than the person.
        val covered = grid.count { (it.toInt() and 0xFF) > 0 }
        assertTrue("covered $covered", covered < person.area * 2)
    }

    /** A sky: a smooth gradient with a little noise. */
    private fun sky(w: Int, h: Int, seed: Int = 1): FloatArray {
        val random = Random(seed)
        return FloatArray(w * h) { i -> 150f + 60f * (i / w) / h + (random.nextFloat() - 0.5f) * 3f }
    }

    /** Darkens a soft round speck of [radius] and [depth] levels at ([cx], [cy]). */
    private fun speck(lum: FloatArray, w: Int, cx: Int, cy: Int, radius: Double, depth: Float) {
        val reach = (radius * 3).toInt()
        for (y in cy - reach..cy + reach) for (x in cx - reach..cx + reach) {
            val d2 = ((x - cx) * (x - cx) + (y - cy) * (y - cy)) / (radius * radius)
            lum[y * w + x] -= (depth * exp(-d2)).toFloat()
        }
    }

    @Test
    fun dustOnTheSkyIsFound() {
        val w = 800
        val h = 600
        val lum = sky(w, h)
        speck(lum, w, 200, 150, 3.0, 12f)
        speck(lum, w, 600, 400, 2.0, 8f)
        speck(lum, w, 400, 300, 5.0, 15f)
        val found = Distractions.dust(lum, w, h, 0.5f)
        assertEquals(3, found.size)
        for ((x, y) in listOf(200 to 150, 600 to 400, 400 to 300)) {
            assertTrue("$x,$y", found.any { kotlin.math.abs(it.x * w - x) < 2 && kotlin.math.abs(it.y * h - y) < 2 })
        }
        assertTrue(found.all { it.radius * max(w, h) in 2f..20f })
    }

    @Test
    fun faintDustNeedsMoreSensitivity() {
        val w = 600
        val h = 400
        val lum = sky(w, h)
        speck(lum, w, 300, 200, 3.0, 4.5f)
        assertEquals(0, Distractions.dust(lum, w, h, 0f).size)
        assertEquals(1, Distractions.dust(lum, w, h, 1f).size)
    }

    @Test
    fun texturesEdgesAndLinesAreNotDust() {
        val w = 600
        val h = 400
        val random = Random(7)
        val lum = FloatArray(w * h) { i ->
            val x = i % w
            val y = i / w
            when {
                // Foliage: strong texture.
                y > 250 -> 60f + random.nextFloat() * 80f
                // A dark wire across the sky.
                y in 120..121 -> 90f
                // A building edge.
                x > 450 -> 70f + 10f * sin(x / 3f)
                else -> 190f + (random.nextFloat() - 0.5f) * 3f
            }
        }
        assertEquals(emptyList<Distractions.Speck>(), Distractions.dust(lum, w, h, 1f))
    }

    /** A sharp dark disk of [radius], as a leaf seen against the sky. */
    private fun leaf(lum: FloatArray, w: Int, cx: Int, cy: Int, radius: Int, value: Float) {
        for (y in cy - radius..cy + radius) for (x in cx - radius..cx + radius) {
            if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= radius * radius) lum[y * w + x] = value
        }
    }

    @Test
    fun leavesAndTwigsAgainstTheSkyAreNotDust() {
        val w = 800
        val h = 600
        val lum = sky(w, h)
        // A branch with leaves along it, a lone dark leaf far from it, and real dust.
        for (x in 100..400) for (y in 300..301) lum[y * w + x] = 40f
        for (x in 110..390 step 25) leaf(lum, w, x, 290 + (x % 3) * 6, 3, 50f)
        leaf(lum, w, 650, 120, 3, 45f)
        speck(lum, w, 600, 450, 3.0, 12f)
        val found = Distractions.dust(lum, w, h, 1f)
        assertEquals(1, found.size)
        assertEquals(600f, found[0].x * w, 2f)
    }

    @Test
    fun aSpeckOfAnotherColorIsNotDust() {
        val w = 800
        val h = 600
        val lum = sky(w, h)
        speck(lum, w, 200, 150, 3.0, 12f)
        // Blue sky; the blot is green.
        val rgb = IntArray(w * h) { i ->
            val v = lum[i].toInt().coerceIn(0, 255)
            (0xFF shl 24) or ((v * 0.7).toInt() shl 16) or ((v * 0.9).toInt() shl 8) or v
        }
        assertEquals(1, Distractions.dust(lum, w, h, 0.5f, rgb = rgb).size)
        for (y in 146..154) for (x in 196..204) {
            val v = lum[y * w + x].toInt().coerceIn(0, 255)
            if ((x - 200) * (x - 200) + (y - 150) * (y - 150) <= 16) rgb[y * w + x] = (0xFF shl 24) or ((v * 0.5).toInt() shl 16) or (v shl 8) or (v * 0.4).toInt()
        }
        assertEquals(0, Distractions.dust(lum, w, h, 0.5f, rgb = rgb).size)
    }

    @Test
    fun spotViewIsBlackOnSmoothAreasAndShowsSpecks() {
        val w = 400
        val h = 300
        val lum = sky(w, h)
        speck(lum, w, 200, 150, 3.0, 12f)
        val view = Distractions.spotView(lum, w, h, 0.5f)
        assertEquals(0, view[50 * w + 50].toInt())
        assertTrue((140..160).any { y -> (190..210).any { x -> view[y * w + x].toInt() != 0 } })
        val white = view.count { it.toInt() != 0 }
        assertTrue("white $white", white < w * h / 100)
    }

    @Test
    fun aPersonIsAnyClassButTheBackground() {
        val classes = SceneParsing.PEOPLE_CLASSES
        val logits = FloatArray(4 * classes)
        logits[0] = 8f // background
        logits[classes + 4] = 8f // clothes
        logits[2 * classes + 1] = 8f // hair
        // The last pixel is unsure between all classes.
        val chance = SceneParsing.personChance(logits, 2)
        assertTrue((chance[0].toInt() and 0xFF) < 5)
        assertTrue((chance[1].toInt() and 0xFF) > 250)
        assertTrue((chance[2].toInt() and 0xFF) > 250)
        assertEquals(255 * 5 / 6.0, (chance[3].toInt() and 0xFF).toDouble(), 1.0)
    }

    @Test
    fun boxBlurAveragesInsideThePicture() {
        val src = floatArrayOf(0f, 3f, 6f, 9f)
        val out = Distractions.boxBlur(src, 4, 1, 1)
        assertEquals(1.5f, out[0], 1e-5f)
        assertEquals(3f, out[1], 1e-5f)
        assertEquals(7.5f, out[3], 1e-5f)
    }
}
