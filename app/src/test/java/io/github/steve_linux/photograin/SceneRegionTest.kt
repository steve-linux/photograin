// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.math.Homography
import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.ln

class SceneRegionTest {
    private fun at(mask: SubjectMask, x: Int, y: Int) = mask.data[y * mask.width + x].toInt() and 255

    @Test fun regionsBelongToTheirMaskType() {
        assertEquals(SceneRegion.forPeople, SceneRegion.of(MaskType.PEOPLE))
        assertEquals(SceneRegion.forLandscape, SceneRegion.of(MaskType.LANDSCAPE))
        assertTrue(SceneRegion.of(MaskType.SKY).isEmpty())
        assertTrue(SceneRegion.forLandscape.all { it.classes.isNotEmpty() && it.classes.all { c -> c in 1..150 } })
        assertEquals(listOf(SceneRegion.EYES, SceneRegion.IRISES, SceneRegion.EYEBROWS, SceneRegion.LIPS, SceneRegion.TEETH),
            SceneRegion.entries.filter { it.facial })
        // No ADE20K class counts for two regions.
        val classes = SceneRegion.forLandscape.flatMap { it.classes.toList() }
        assertEquals(classes.size, classes.toSet().size)
    }

    @Test fun aMaskSelectsARegionOfItsOwnType() {
        assertEquals(SceneRegion.HAIR, Mask(MaskType.PEOPLE, region = SceneRegion.HAIR).sceneRegion)
        // A landscape mask left with a people region (the default) selects water.
        assertEquals(SceneRegion.WATER, Mask(MaskType.LANDSCAPE).sceneRegion)
        assertEquals(SceneRegion.FACE_SKIN, Mask(MaskType.PEOPLE, region = SceneRegion.MOUNTAINS).sceneRegion)
        assertNull(Mask(MaskType.BRUSH, region = SceneRegion.HAIR).sceneRegion)
    }

    @Test fun newMasksAreRasterMasksWithAVisibleStart() {
        val people = LocalAdjustment.create(MaskType.PEOPLE, Homography.IDENTITY, 96, 64)
        val landscape = LocalAdjustment.create(MaskType.LANDSCAPE, Homography.IDENTITY, 96, 64)
        assertEquals(SceneRegion.FACE_SKIN, people.mask.sceneRegion)
        assertEquals(SceneRegion.WATER, landscape.mask.sceneRegion)
        assertNotEquals(0f, people.exposure)
        assertNotEquals(0f, landscape.exposure)
        assertTrue(LocalAdjustment.usesRaster(MaskType.PEOPLE) && LocalAdjustment.usesRaster(MaskType.LANDSCAPE))
        assertTrue(people.mask.usesRaster)
        assertEquals(0f, people.mask.weight(0.5f, 0.5f, 1f, 1f))
        val uniforms = ShaderParams.maskUniforms(listOf(people, landscape))
        assertEquals(2f, uniforms.opt[0], 0f)
        assertEquals(2f, uniforms.opt[4], 0f)
    }

    @Test fun subjectsGiveEachMaskItsRegion() {
        val hair = SubjectMask(2, 2, ByteArray(4) { 255.toByte() })
        val water = SubjectMask(2, 2, ByteArray(4) { 100 })
        val subjects = Subjects(regions = mapOf(SceneRegion.HAIR to hair, SceneRegion.WATER to water))
        assertSame(hair, subjects.of(Mask(MaskType.PEOPLE, region = SceneRegion.HAIR)))
        assertSame(water, subjects.of(Mask(MaskType.LANDSCAPE)))
        assertNull(subjects.of(Mask(MaskType.PEOPLE, region = SceneRegion.LIPS)))
        assertNull(subjects.of(Mask(MaskType.SKY)))
    }

    @Test fun compoundMasksCombineRegions() {
        val r = CompoundRaster(4, 4)
        val hair = SubjectMask(r.width, r.height, ByteArray(r.width * r.height) { if (it % r.width < r.width / 2) 255.toByte() else 0 })
        val face = SubjectMask(r.width, r.height, ByteArray(r.width * r.height) { if (it / r.width < r.height / 2) 255.toByte() else 0 })
        val subjects = Subjects(regions = mapOf(SceneRegion.HAIR to hair, SceneRegion.FACE_SKIN to face))
        val mask = Mask(MaskType.PEOPLE, region = SceneRegion.HAIR,
            parts = listOf(MaskPart(Mask(MaskType.PEOPLE, region = SceneRegion.FACE_SKIN), MaskOperation.ADD)))
        assertTrue(r.sync(mask, subjects))
        assertEquals(255, r.data[0].toInt() and 255)
        assertEquals(255, r.data[r.width - 1].toInt() and 255)
        assertEquals(0, r.data[r.data.size - 1].toInt() and 255)
        // Changing only the region of a part redraws.
        val other = mask.copy(parts = listOf(MaskPart(Mask(MaskType.PEOPLE, region = SceneRegion.HAIR))))
        assertTrue(r.sync(other, subjects))
        assertEquals(0, r.data[r.width - 1].toInt() and 255)
    }

    @Test fun recipesKeepTheRegionAndReadOldOnes() {
        val edit = EditState(masks = listOf(LocalAdjustment(mask = Mask(MaskType.LANDSCAPE, region = SceneRegion.MOUNTAINS))))
        assertEquals(edit, EditState.fromJson(edit.toJson()))
        val old = EditState(masks = listOf(LocalAdjustment(mask = Mask(MaskType.SKY)))).toJson()
        assertFalse(old.contains("region"))
        assertEquals(MaskType.SKY, EditState.fromJson(old)!!.masks.single().mask.type)
    }

    @Test fun peopleChanceIsTheSoftmaxOfItsClass() {
        val n = 2
        // Pixel 0: all classes equal; pixel 1: hair far ahead; pixels 2, 3: clothes ahead.
        val logits = FloatArray(n * n * SceneParsing.PEOPLE_CLASSES)
        logits[1 * 6 + 1] = 20f
        logits[2 * 6 + 4] = ln(5f)
        logits[3 * 6 + 4] = 20f
        val hair = SceneParsing.peopleChance(logits, SceneRegion.HAIR, n)
        assertEquals(43, hair[0].toInt() and 255) // 255 / 6
        assertEquals(255, hair[1].toInt() and 255)
        val clothes = SceneParsing.peopleChance(logits, SceneRegion.CLOTHES, n)
        assertEquals(128, clothes[2].toInt() and 255) // 5 / (5 + 5)
        assertEquals(255, clothes[3].toInt() and 255)
        assertThrows(IllegalArgumentException::class.java) { SceneParsing.peopleChance(logits, SceneRegion.EYES, n) }
    }

    @Test fun landscapeChanceSumsTheClassesOfARegion() {
        val n = 1
        val logits = FloatArray(SceneParsing.LANDSCAPE_CLASSES) { -50f }
        logits[17] = 0f // mountain
        logits[69] = 0f // hill
        logits[3] = ln(2f) // sky
        // (1 + 1) / (1 + 1 + 2), less what the other classes take.
        assertEquals(127.5f, (SceneParsing.landscapeChance(logits, SceneRegion.MOUNTAINS, n)[0].toInt() and 255).toFloat(), 0.5f)
        assertEquals(0, SceneParsing.landscapeChance(logits, SceneRegion.WATER, n)[0].toInt() and 255)
    }

    @Test fun toMaskIsEmptyWithoutEnoughSurePixels() {
        val n = 100
        val almost = ByteArray(n * n) { if (it < 15) 255.toByte() else 120 }
        assertTrue(SceneParsing.toMask(almost, BaseOrientation(), 50, 40, n).data.all { it.toInt() == 0 })
        val found = ByteArray(n * n) { if (it < 25) 255.toByte() else 0 }
        assertEquals(255, at(SceneParsing.toMask(found, BaseOrientation(), 100, 100, n), 2, 0))
        // A face part is small: one sure value is enough when asked.
        val eye = ByteArray(n * n).also { it[5050] = 255.toByte() }
        assertTrue(SceneParsing.toMask(eye, BaseOrientation(), 100, 100, n, minFound = 1).data.any { it.toInt() != 0 })
    }

    @Test fun facesAreTheLargeGroupsOfFaceSkin() {
        val n = 64
        val chance = ByteArray(n * n)
        fun fill(x0: Int, y0: Int, x1: Int, y1: Int) { for (y in y0 until y1) for (x in x0 until x1) chance[y * n + x] = 200.toByte() }
        fill(4, 4, 14, 16) // 120 pixels
        fill(30, 30, 50, 50) // 400 pixels
        fill(60, 60, 63, 63) // 9 pixels: too small
        val faces = SceneParsing.faces(chance, n)
        assertEquals(2, faces.size)
        assertEquals(SceneParsing.Box(30f / n, 30f / n, 50f / n, 50f / n), faces[0])
        assertEquals(SceneParsing.Box(4f / n, 4f / n, 14f / n, 16f / n), faces[1])
        val (left, top, side) = SceneParsing.faceCrop(faces[1], 640, 640)
        assertEquals(10f * 12 * 1.5f, side, 1e-3f)
        assertEquals(9f * 10 - side / 2, left, 1e-3f)
        assertEquals(10f * 10 - side / 2, top, 1e-3f)
    }

    @Test fun uprightMatchesTheModelInputForEveryOrientation() {
        val w = 6
        val h = 4
        val pixels = IntArray(w * h) { it + 1 }
        for (tag in 1..8) {
            val base = BaseOrientation.fromExif(tag)
            val upright = SceneParsing.upright(pixels, w, h, base)
            val uw = if (base.quarterTurns % 2 == 0) w else h
            val uh = if (base.quarterTurns % 2 == 0) h else w
            // The model input squeezes the upright photo to a square: on a square photo the two agree.
            val square = IntArray(16) { it + 1 }
            val viaModel = SubjectMask.modelInput(square.map { 0xFF000000.toInt() or it }.toIntArray(), 4, 4, base, 4).map { it and 0xFFFFFF }
            assertEquals("orientation $tag", viaModel, SceneParsing.upright(square, 4, 4, base).toList())
            assertEquals(w * h, upright.toSet().size)
            // Corners stay corners.
            val corners = setOf(1, w, w * (h - 1) + 1, w * h)
            assertEquals(corners, setOf(upright[0], upright[uw - 1], upright[uw * (uh - 1)], upright[uw * uh - 1]))
        }
    }

    @Test fun cropResamplesAndPadsWithBlack() {
        val w = 4
        val pixels = IntArray(w * w) { 0xFF000000.toInt() or (it * 10) }
        val same = SceneParsing.crop(pixels, w, w, 0f, 0f, 4f, 4)
        assertArrayEquals(pixels, same)
        val outside = SceneParsing.crop(pixels, w, w, 10f, 10f, 4f, 2)
        assertTrue(outside.all { it == 0xFF000000.toInt() })
    }

    @Test fun polygonsCirclesAndHolesAreDrawn() {
        val square = floatArrayOf(0.25f, 0.25f, 0.75f, 0.25f, 0.75f, 0.75f, 0.25f, 0.75f)
        val inner = floatArrayOf(0.4f, 0.4f, 0.6f, 0.4f, 0.6f, 0.6f, 0.4f, 0.6f)
        assertTrue(SceneParsing.inside(square, 0.5f, 0.5f))
        assertFalse(SceneParsing.inside(square, 0.1f, 0.5f))
        val n = 40
        val ring = SceneParsing.draw(listOf(SceneParsing.Shape(polygons = listOf(square), holes = listOf(inner))), 100, 100, n)
        assertEquals(255, ring[12 * n + 12].toInt() and 255)
        assertEquals(0, ring[20 * n + 20].toInt() and 255)
        assertEquals(0, ring[2 * n + 2].toInt() and 255)
        // An iris: a circle of 10 photo pixels, cut by the eye.
        val eye = floatArrayOf(0.3f, 0.45f, 0.5f, 0.45f, 0.5f, 0.55f, 0.3f, 0.55f)
        val iris = SceneParsing.draw(listOf(SceneParsing.Shape(circles = listOf(Triple(0.5f, 0.5f, 10f)), clip = listOf(eye))), 100, 100, n)
        assertEquals(255, iris[20 * n + 19].toInt() and 255) // inside both
        assertEquals(0, iris[20 * n + 21].toInt() and 255) // in the circle, past the eye
        assertEquals(0, iris[16 * n + 19].toInt() and 255) // in the eye's box, outside the circle... and the eye
    }

    @Test fun facialShapesFollowTheLandmarks() {
        // Landmarks all on one spot, but the contours used for each region spread out as a ring.
        val marks = FloatArray(SceneParsing.FACE_POINTS * 3) { 128f }
        fun ring(ids: IntArray, cx: Float, cy: Float, r: Float) = ids.forEachIndexed { k, i ->
            val a = 2 * Math.PI * k / ids.size
            marks[3 * i] = cx + r * kotlin.math.cos(a).toFloat()
            marks[3 * i + 1] = cy + r * kotlin.math.sin(a).toFloat()
        }
        ring(SceneParsing.LIPS_OUTER, 128f, 180f, 40f)
        ring(SceneParsing.LIPS_INNER, 128f, 180f, 15f)
        // A 256 crop at (100, 50) of a 1000 x 800 photo, at scale 2.
        val shape = SceneParsing.facialShape(SceneRegion.LIPS, marks, 100f, 50f, 512f, 1000, 800)
        val drawn = SceneParsing.draw(listOf(shape), 1000, 800, 200)
        // The lips' center is at (100 + 256, 50 + 360) = (356, 410) in the photo: a hole.
        fun value(px: Float, py: Float) = drawn[(py / 800 * 200).toInt() * 200 + (px / 1000 * 200).toInt()].toInt() and 255
        assertEquals(0, value(356f, 410f))
        assertEquals(255, value(356f + 55f, 410f))
        assertEquals(0, value(356f + 100f, 410f))
        val teeth = SceneParsing.draw(listOf(SceneParsing.facialShape(SceneRegion.TEETH, marks, 100f, 50f, 512f, 1000, 800)), 1000, 800, 200)
        assertEquals(255, teeth[(410f / 800 * 200).toInt() * 200 + (356f / 1000 * 200).toInt()].toInt() and 255)
    }
}
