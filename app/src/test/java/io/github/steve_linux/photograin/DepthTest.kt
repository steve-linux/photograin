// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class DepthTest {
    private fun at(mask: SubjectMask, x: Int, y: Int) = mask.data[y * mask.width + x].toInt() and 255

    @Test fun aRangeIsFullInsideAndFadesOutside() {
        val r = DepthRange(0.4f, 0.6f, 0.1f)
        assertEquals(1f, r.weight(0.4f), 1e-6f)
        assertEquals(1f, r.weight(0.5f), 1e-6f)
        assertEquals(1f, r.weight(0.6f), 1e-6f)
        assertEquals(0f, r.weight(0.25f), 1e-6f)
        assertEquals(0f, r.weight(0.75f), 1e-6f)
        assertEquals(0.5f, r.weight(0.35f), 1e-4f)
        assertEquals(0.5f, r.weight(0.65f), 1e-4f)
        // The ends of the scale do not fade: the nearest thing is fully in a range up to 1.
        assertEquals(1f, DepthRange(0.8f, 1f, 0.3f).weight(1f), 1e-6f)
        assertEquals(1f, DepthRange(0f, 0.2f, 0.3f).weight(0f), 1e-6f)
        // Swapped ends select the same.
        assertEquals(r.weight(0.37f), DepthRange(0.6f, 0.4f, 0.1f).weight(0.37f), 1e-6f)
    }

    @Test fun focusingMovesTheRangeKeepingItsWidth() {
        val r = DepthRange(0.1f, 0.3f, 0.2f)
        val f = r.focusedOn(0.5f)
        assertEquals(0.4f, f.low, 1e-6f)
        assertEquals(0.6f, f.high, 1e-6f)
        assertEquals(0.2f, f.feather, 0f)
        // It stays within the scale.
        assertEquals(1f, r.focusedOn(0.98f).high, 1e-6f)
        assertEquals(0.8f, r.focusedOn(0.98f).low, 1e-6f)
        assertEquals(0f, r.focusedOn(0.02f).low, 1e-6f)
    }

    @Test fun aDepthBlurIsSharpAtTheFocusAndBlurredAwayFromIt() {
        val blur = LocalAdjustment.depthBlur(0.5f)
        assertTrue(blur.isDepthBlur)
        assertFalse(blur.isBackgroundBlur)
        assertTrue(blur.onlyBlurs)
        assertTrue(blur.mask.usesRaster)
        val depth = blur.mask.depth
        assertEquals(0.5f, (depth.low + depth.high) / 2f, 1e-6f)
        // The mask is inverted, so its strength is 1 - weight: none at the focus, growing away from it.
        assertEquals(0f, 1f - depth.weight(0.5f), 1e-6f)
        val near = 1f - depth.weight(0.65f)
        val far = 1f - depth.weight(0.85f)
        assertTrue(near > 0f && far > near)
        assertEquals(1f, 1f - depth.weight(0.05f), 1e-6f)
    }

    @Test fun depthMasksAreRasterMasksSeededFromTheDepth() {
        val local = LocalAdjustment.create(MaskType.DEPTH, Homography.IDENTITY, 96, 64)
        assertEquals(MaskType.DEPTH, local.mask.type)
        assertNotEquals(0f, local.exposure)
        assertEquals(0f, local.mask.weight(0.5f, 0.5f, 1f, 0.66f), 0f)
        assertEquals(2f, ShaderParams.maskUniforms(listOf(local)).opt[0], 0f)

        val map = DepthMap(SubjectMask(4, 1, byteArrayOf(0, 85, 170.toByte(), 255.toByte())))
        val subjects = Subjects(depth = map)
        val band = subjects.of(Mask(MaskType.DEPTH, depth = DepthRange(0.6f, 1f, 0.05f)))!!
        assertEquals(listOf(0, 0, 255, 255), (0 until 4).map { at(band, it, 0) })
        // The same range gives the same mask, so the raster is not redrawn.
        assertSame(band, subjects.of(Mask(MaskType.DEPTH, depth = DepthRange(0.6f, 1f, 0.05f))))
        assertNull(Subjects().of(Mask(MaskType.DEPTH)))
        assertEquals(170 / 255f, map.depthAt(0.6f, 0.5f), 1e-6f)
    }

    @Test fun aCompoundRasterSelectsByDepth() {
        val r = CompoundRaster(4, 4)
        val values = ByteArray(r.width * r.height) { i -> if (i % r.width < r.width / 2) 0 else 255.toByte() }
        val subjects = Subjects(depth = DepthMap(SubjectMask(r.width, r.height, values)))
        assertTrue(r.sync(Mask(MaskType.DEPTH, depth = DepthRange(0.5f, 1f, 0.1f)), subjects))
        assertEquals(0, r.data[0].toInt() and 255)
        assertEquals(255, r.data[r.width - 1].toInt() and 255)
        assertFalse(r.sync(Mask(MaskType.DEPTH, depth = DepthRange(0.5f, 1f, 0.1f)), subjects))
        assertTrue(r.sync(Mask(MaskType.DEPTH, depth = DepthRange(0f, 0.2f, 0.1f)), subjects))
        assertEquals(255, r.data[0].toInt() and 255)
        assertEquals(0, r.data[r.width - 1].toInt() and 255)
    }

    @Test fun theModelOutputIsStretchedAndTurnedToTheSource() {
        val n = 16
        // Upright, nearer towards the bottom: what a model sees in most photos.
        val raw = FloatArray(n * n) { (it / n).toFloat() * 3f + 10f }
        val plain = DepthMap.fromModel(raw, BaseOrientation(), 32, 32, n)
        assertTrue(at(plain.map, 16, 1) < 20)
        assertTrue(at(plain.map, 16, 30) > 235)
        // Turned a quarter clockwise to be upright, the stored right side becomes the bottom.
        val turned = DepthMap.fromModel(raw, BaseOrientation(quarterTurns = 1), 32, 32, n)
        assertTrue(at(turned.map, 30, 16) > 235)
        assertTrue(at(turned.map, 1, 16) < 20)
    }

    @Test fun theGuidedFilterFollowsTheEdgesOfThePhoto() {
        val w = 40
        val h = 10
        // A sharp edge in the photo at x = 20; the depth knows it only roughly, as a ramp.
        val guide = FloatArray(w * h) { if (it % w < 20) 0.1f else 0.9f }
        val depth = FloatArray(w * h) { ((it % w - 14) / 12f).coerceIn(0f, 1f) }
        val out = DepthMap.guidedFilter(guide, depth, w, h, 4, 1e-3f)
        val row = 5 * w
        assertTrue(abs(out[row + 21] - out[row + 18]) > abs(depth[row + 21] - depth[row + 18]))
        // A flat depth stays flat.
        val flat = DepthMap.guidedFilter(guide, FloatArray(w * h) { 0.4f }, w, h, 4, 1e-3f)
        assertTrue(flat.all { abs(it - 0.4f) < 1e-4f })
        val mean = DepthMap.boxMean(FloatArray(9) { it.toFloat() }, 3, 3, 1)
        assertEquals(4f, mean[4], 1e-6f)
        assertEquals(2f, mean[0], 1e-6f)
    }

    @Test fun aDepthMaskIsSavedAndReadBack() {
        val json = Json { ignoreUnknownKeys = true }
        val mask = Mask(MaskType.DEPTH, invert = true, depth = DepthRange(0.3f, 0.45f, 0.4f), points = listOf(0.2f, 0.7f))
        assertEquals(mask, json.decodeFromString(Mask.serializer(), json.encodeToString(Mask.serializer(), mask)))
        // Older recipes have no depth: the default range.
        assertEquals(DepthRange(), json.decodeFromString(Mask.serializer(), "{\"type\":\"RADIAL\"}").depth)
    }

    @Test fun theDepthPackIsKnown() {
        assertSame(ModelPack.DEPTH, ModelPack.bySha256(ModelPack.DEPTH.sha256))
        assertSame(ModelPack.DEPTH, ModelPack.bySize(ModelPack.DEPTH.bytes))
        assertEquals(ModelPack.all.size, ModelPack.all.map { it.id }.toSet().size)
        assertEquals(ModelPack.all.size, ModelPack.all.map { it.bytes }.toSet().size)
    }
}
