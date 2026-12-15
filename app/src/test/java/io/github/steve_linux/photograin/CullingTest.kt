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
import kotlin.math.pow
import kotlin.math.roundToInt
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

    /** A colored photo: a warm subject on a blue sky gradient with some texture, as ARGB. */
    private fun colorPhoto(w: Int, h: Int, seed: Int) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val cx = 80 + 50 * seed
        val cy = 60 + 25 * seed
        val inSubject = (x - cx) * (x - cx) + (y - cy) * (y - cy) < 45 * 45
        val sky = 200f - 0.5f * y + 20f * sin(x / 39f) + 10f * sin(y / 11f + x / 13f)
        val r = (if (inSubject) 150f else sky * 0.6f).coerceIn(0f, 255f).toInt()
        val g = (if (inSubject) 90f else sky * 0.8f).coerceIn(0f, 255f).toInt()
        val b = (if (inSubject) 60f else sky).coerceIn(0f, 255f).toInt()
        (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** [pixels] made [stops] brighter (or darker) in linear light, then clipped, as a camera or editor would. */
    private fun exposed(pixels: IntArray, stops: Float): IntArray {
        val gain = 2f.pow(stops)
        fun linear(v: Int) = (v / 255f).let { if (it <= 0.04045f) it / 12.92f else ((it + 0.055f) / 1.055f).pow(2.4f) }
        fun encoded(l: Float): Int {
            val c = l.coerceIn(0f, 1f)
            val v = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1 / 2.4f) - 0.055f
            return (v * 255f).roundToInt().coerceIn(0, 255)
        }
        return IntArray(pixels.size) {
            val c = pixels[it]
            (0xFF shl 24) or (encoded(linear(c shr 16 and 0xFF) * gain) shl 16) or
                (encoded(linear(c shr 8 and 0xFF) * gain) shl 8) or encoded(linear(c and 0xFF) * gain)
        }
    }

    private fun analysisOf(pixels: IntArray, w: Int, h: Int): ShotAnalysis {
        val gray = Culling.luma(pixels)
        return ShotAnalysis(Culling.perceptualHash(gray, w, h), Culling.meanColor(pixels), Culling.sharpness(gray, w, h), clipped = Culling.clipped(gray))
    }

    @Test
    fun brighterAndDarkerCopiesAreStillDuplicates() {
        val w = 320
        val h = 240
        val original = colorPhoto(w, h, 1)
        // Taken days apart, so only the duplicate test can join them.
        val day = 86_400_000L
        val shots = listOf(-1f, 0f, 1f, 1.5f).mapIndexed { i, stops ->
            Shot("copy$stops", i * day, analysisOf(if (stops == 0f) original else exposed(original, stops), w, h))
        } + Shot("other", 0, analysisOf(colorPhoto(w, h, 3), w, h))
        for (strictness in Culling.Strictness.entries) {
            val groups = Culling.groups(shots, strictness)
            assertEquals(strictness.name, 1, groups.size)
            assertEquals(strictness.name, 4, groups[0].verdicts.size)
            assertTrue(strictness.name, groups[0].duplicates)
        }
    }

    @Test
    fun colorSharesIgnoreBrightnessButNotHue() {
        fun a(color: List<Float>) = ShotAnalysis(0, color, 1f)
        assertTrue(Culling.colorClose(a(listOf(0.35f, 0.44f, 0.53f)), a(listOf(0.49f, 0.60f, 0.72f))))
        assertFalse(Culling.colorClose(a(listOf(0.35f, 0.44f, 0.53f)), a(listOf(0.6f, 0.4f, 0.25f))))
        // Too dark to tell a color: left to the hash.
        assertTrue(Culling.colorClose(a(listOf(0.005f, 0.004f, 0.001f)), a(listOf(0.3f, 0.5f, 0.2f))))
    }

    @Test
    fun ranksShareTiesAndKeepOrder() {
        val r = Culling.ranks(floatArrayOf(10f, 255f, 255f, 0f))
        assertEquals(1f / 3, r[0], 1e-6f)
        assertEquals(r[1], r[2], 0f)
        assertEquals(0f, r[3], 0f)
        assertTrue(r[1] > r[0])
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
