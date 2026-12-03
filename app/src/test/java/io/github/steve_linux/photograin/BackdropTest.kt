// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.*
import io.github.steve_linux.photograin.render.ShaderParams
import org.junit.Assert.*
import org.junit.Test

class BackdropTest {
    private fun sample(map: FloatArray, x: Float, y: Float) =
        floatArrayOf(0.5f + (x - 0.5f) * map[2] + map[0], 0.5f + (y - 0.5f) * map[3] + map[1])

    @Test fun widerPictureIsCroppedAtTheSides() {
        // A 3:2 photo in front of a 16:9 picture: the picture's full height, its middle part.
        val map = ShaderParams.backdropMap(3000, 2000, 1920, 1080)
        assertEquals(1f, map[3], 1e-6f)
        val left = sample(map, 0f, 0f)
        val right = sample(map, 1f, 1f)
        assertEquals(0f, left[1], 1e-6f)
        assertEquals(1f, right[1], 1e-6f)
        // Width kept: (3/2) / (16/9) of the picture, centred.
        assertEquals((1f - 1.5f / (16f / 9f)) / 2f, left[0], 1e-5f)
        assertEquals(1f - left[0], right[0], 1e-5f)
    }

    @Test fun tallerPictureIsCroppedTopAndBottom() {
        val map = ShaderParams.backdropMap(1920, 1080, 1000, 1000)
        assertEquals(1f, map[2], 1e-6f)
        assertEquals(1080f / 1920f, map[3], 1e-6f)
    }

    @Test fun samePictureShapeIsNotCropped() {
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 1f), ShaderParams.backdropMap(400, 300, 800, 600), 1e-6f)
    }

    @Test fun photoBackgroundCutsOutAndSurvivesTheRecipe() {
        val id = "0b8f4e2a-5c1d-4f7e-9a3b-2d6c8e1f0a45"
        val edit = EditState(
            masks = listOf(
                LocalAdjustment(exposure = 0.3f),
                LocalAdjustment(mask = Mask(MaskType.SUBJECT), background = Background.IMAGE, backgroundImage = id),
            ),
        )
        assertEquals(1, LocalAdjustment.cutoutIndex(edit.masks))
        val back = EditState.fromJson(edit.toJson())
        assertEquals(edit, back)
        assertEquals(id, back!!.masks[1].backgroundImage)
    }

    @Test fun oldRecipesHaveNoBackgroundPicture() {
        val edit = EditState(masks = listOf(LocalAdjustment(background = Background.COLOR)))
        val back = EditState.fromJson(edit.toJson())!!
        assertNull(back.masks[0].backgroundImage)
        assertEquals(Background.COLOR, back.masks[0].background)
    }
}
