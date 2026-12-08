// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.CullReason
import io.github.steve_linux.photograin.model.Culling
import io.github.steve_linux.photograin.model.Shot
import io.github.steve_linux.photograin.model.ShotAnalysis
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class CullingTest {
    /** A scene of soft shapes and fine detail, shifted by [dx] pixels and brightened by [gain]. */
    private fun scene(w: Int, h: Int, seed: Int, dx: Int = 0, gain: Float = 1f): FloatArray = FloatArray(w * h) { i ->
        val x = (i % w + dx).toFloat()
        val y = (i / w).toFloat()
        val v = 128f + 60f * sin(x / (17f + seed * 7)) * sin(y / (23f + seed * 3)) +
            40f * sin((x + y * seed) / (9f + seed)) + if ((x.toInt() / 6 + y.toInt() / 6) % 2 == 0) 15f else -15f
        (v * gain).coerceIn(0f, 255f)
    }

    private fun blur(g: FloatArray, w: Int, h: Int, radius: Int): FloatArray = FloatArray(w * h) { i ->
        val x = i % w
        val y = i / w
        var sum = 0f
        var n = 0
        for (dy in -radius..radius) for (dx in -radius..radius) {
            val xx = (x + dx).coerceIn(0, w - 1)
            val yy = (y + dy).coerceIn(0, h - 1)
            sum += g[yy * w + xx]
            n++
        }
        sum / n
    }

    @Test
    fun hashKeepsLookalikesNearAndOthersFar() {
        val w = 320
        val h = 240
        // Large shapes, as a photo has at the hash's scale: a sky gradient, a subject, some texture.
        fun photo(seed: Int, dx: Int = 0) = FloatArray(w * h) { i ->
            val x = i % w + dx
            val y = i / w
            val cx = 80 + 50 * seed
            val cy = 60 + 25 * seed
            val inSubject = (x - cx) * (x - cx) + (y - cy) * (y - cy) < (40 + 5 * seed) * (40 + 5 * seed)
            val v = 200f - 0.5f * y + (if (inSubject) -90f else 0f) + 20f * sin(x / (30f + 9 * seed)) + 10f * sin(y / 11f + x / 13f)
            v.coerceIn(0f, 255f)
        }
        val base = photo(1)
        val hash = Culling.perceptualHash(base, w, h)
        val brighter = Culling.perceptualHash(FloatArray(base.size) { (base[it] * 1.15f).coerceAtMost(255f) }, w, h)
        val shifted = Culling.perceptualHash(photo(1, dx = 4), w, h)
        val softer = Culling.perceptualHash(blur(base, w, h, 2), w, h)
        val other = Culling.perceptualHash(photo(4), w, h)
        assertTrue(Culling.distance(hash, brighter) <= 6)
        assertTrue(Culling.distance(hash, shifted) <= 10)
        assertTrue(Culling.distance(hash, softer) <= 6)
        assertTrue(Culling.distance(hash, other) > 18)
    }

    @Test
    fun hashOfASmallerCopyMatches() {
        val big = scene(640, 480, 2)
        // Every other pixel: the same photo at half size.
        val small = FloatArray(320 * 240) { i -> big[(i / 320) * 2 * 640 + (i % 320) * 2] }
        assertTrue(Culling.distance(Culling.perceptualHash(big, 640, 480), Culling.perceptualHash(small, 320, 240)) <= 4)
    }

    @Test
    fun blurLowersSharpness() {
        val w = 300
        val h = 200
        val sharp = scene(w, h, 3)
        val soft = blur(sharp, w, h, 2)
        assertTrue(Culling.sharpness(sharp, w, h) > 2 * Culling.sharpness(soft, w, h))
        assertTrue(Culling.sharpnessIn(sharp, w, h, 50, 50, 150, 120)!! > Culling.sharpnessIn(soft, w, h, 50, 50, 150, 120)!!)
        assertEquals(null, Culling.sharpnessIn(sharp, w, h, 10, 10, 12, 12))
    }

    @Test
    fun clippingCountsWhitesAndBlacks() {
        val g = FloatArray(100) { if (it < 10) 255f else if (it < 15) 0f else 120f }
        assertEquals(0.15f, Culling.clipped(g), 1e-6f)
    }

    /** Landmarks with both eyes [width] wide and [height] tall. */
    private fun eyes(width: Float, height: Float): FloatArray {
        val l = FloatArray(478 * 3)
        fun set(i: Int, x: Float, y: Float) { l[3 * i] = x; l[3 * i + 1] = y }
        for ((ids, cx) in listOf(intArrayOf(33, 160, 158, 133, 153, 144) to 90f, intArrayOf(362, 385, 387, 263, 373, 380) to 170f)) {
            set(ids[0], cx - width / 2, 100f)
            set(ids[3], cx + width / 2, 100f)
            set(ids[1], cx - width / 6, 100f - height / 2)
            set(ids[2], cx + width / 6, 100f - height / 2)
            set(ids[5], cx - width / 6, 100f + height / 2)
            set(ids[4], cx + width / 6, 100f + height / 2)
        }
        return l
    }

    @Test
    fun eyeOpennessIsTheEyeAspectRatio() {
        assertEquals(0.3f, Culling.eyeOpenness(eyes(40f, 12f)), 1e-4f)
        assertTrue(Culling.eyeOpenness(eyes(40f, 3f)) < Culling.CLOSED_EYES)
        val box = Culling.eyeBox(eyes(40f, 12f))
        assertTrue(box[0] < 70f && box[2] > 190f && box[1] < 94f && box[3] > 106f)
    }

    private fun shot(
        uri: String,
        seconds: Long,
        hash: Long,
        sharpness: Float = 100f,
        eyes: List<Float> = emptyList(),
        faceSharpness: Float? = null,
        clipped: Float = 0f,
        color: List<Float> = listOf(0.5f, 0.5f, 0.5f),
    ) = Shot(uri, seconds * 1000, ShotAnalysis(hash, color, sharpness, faceSharpness, clipped, eyes, facesChecked = true))

    @Test
    fun burstsAndCopiesAreGroupedAndTheRestLeftOut() {
        val a = 0x0F0F_0F0F_0F0F_0F0FL
        val b = 0x3C3C_A5A5_5A5A_C3C3L
        val shots = listOf(
            // A burst: a few bits apart, seconds apart.
            shot("burst1", 0, a), shot("burst2", 2, a xor 0b1011_0000_0001), shot("burst3", 4, a xor 0b111_0000_0000_0110),
            // A copy of b made days later.
            shot("orig", 100, b), shot("copy", 100 + 3 * 86_400, b xor 1),
            // Looks like the burst but taken ten minutes later: similar, not a copy.
            shot("later", 600, a xor (0xFFL shl 40)),
            // Unrelated.
            shot("alone", 50, a.inv()),
            // Same hash as the burst, very different colors.
            shot("redder", 3, a, color = listOf(0.9f, 0.3f, 0.3f)),
        )
        val groups = Culling.groups(shots)
        assertEquals(2, groups.size)
        val copies = groups.single { g -> g.verdicts.any { it.shot.uri == "orig" } }
        assertTrue(copies.duplicates)
        assertEquals(listOf("orig", "copy"), copies.verdicts.map { it.shot.uri })
        val burst = groups.single { g -> g.verdicts.any { it.shot.uri == "burst1" } }
        assertFalse(burst.duplicates)
        assertEquals(listOf("burst1", "burst2", "burst3"), burst.verdicts.map { it.shot.uri })
        // Newest group first.
        assertEquals("orig", groups.first().verdicts.first().shot.uri)
        // A looser setting lets the later shot join the burst.
        val loose = Culling.groups(shots, Culling.Strictness.LOOSE)
        assertEquals(4, loose.single { g -> g.verdicts.any { it.shot.uri == "burst1" } }.verdicts.size)
    }

    @Test
    fun theSharpestIsSuggestedAndBlurryOnesSaid() {
        val verdicts = Culling.rank(listOf(shot("a", 0, 0, 40f), shot("b", 1, 0, 120f), shot("c", 2, 0, 100f)))
        assertEquals("b", verdicts.single { it.best }.shot.uri)
        assertTrue(CullReason.SHARPEST in verdicts[1].reasons)
        assertTrue(CullReason.BLURRY in verdicts[0].reasons)
        assertFalse(CullReason.BLURRY in verdicts[2].reasons)
    }

    @Test
    fun closedEyesLoseToASlightlySofterPhotoWithOpenEyes() {
        val verdicts = Culling.rank(
            listOf(
                shot("closed", 0, 0, eyes = listOf(0.31f, 0.08f), faceSharpness = 100f),
                shot("open", 1, 0, eyes = listOf(0.30f, 0.29f), faceSharpness = 85f),
            ),
        )
        val best = verdicts.single { it.best }
        assertEquals("open", best.shot.uri)
        assertTrue(CullReason.EYES_OPEN in best.reasons)
        assertTrue(CullReason.EYES_CLOSED in verdicts[0].reasons)
    }

    @Test
    fun focusAtTheEyesCountsOnlyWhenEveryPhotoHasIt() {
        val verdicts = Culling.rank(
            listOf(
                shot("sharpBackground", 0, 0, sharpness = 200f, eyes = listOf(0.3f), faceSharpness = 40f),
                shot("sharpFace", 1, 0, sharpness = 150f, eyes = listOf(0.3f), faceSharpness = 90f),
            ),
        )
        assertEquals("sharpFace", verdicts.single { it.best }.shot.uri)
        val mixed = Culling.rank(
            listOf(
                shot("noFace", 0, 0, sharpness = 200f),
                shot("face", 1, 0, sharpness = 150f, eyes = listOf(0.3f), faceSharpness = 90f),
            ),
        )
        assertEquals(1, mixed.count { it.best })
    }

    @Test
    fun clippedLightCostsAndTiesGoToTheFirst() {
        val verdicts = Culling.rank(listOf(shot("blown", 0, 0, clipped = 0.2f), shot("fine", 1, 0, clipped = 0.01f)))
        assertEquals("fine", verdicts.single { it.best }.shot.uri)
        assertTrue(CullReason.BADLY_EXPOSED in verdicts[0].reasons)
        val tie = Culling.rank(listOf(shot("first", 0, 0), shot("second", 1, 0)), duplicates = true)
        assertEquals("first", tie.single { it.best }.shot.uri)
        assertTrue(CullReason.DUPLICATE in tie[1].reasons)
        assertFalse(CullReason.DUPLICATE in tie[0].reasons)
    }
}
