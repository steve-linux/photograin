// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.LiveOrientation
import io.github.steve_linux.photograin.model.Look
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.VideoEdit
import io.github.steve_linux.photograin.model.VideoTrim
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveVideoTest {
    /** Texture position (GL, bottom row first) sampled for output position ([x], [y]) (top row first). */
    private fun map(rotation: Int, mirror: Boolean, x: Float, y: Float): Pair<Float, Float> {
        val m = LiveOrientation.outputToTexture(rotation, mirror)
        return (m[0] * x + m[1] * y + m[2]) to (m[3] * x + m[4] * y + m[5])
    }

    private fun assertMaps(rotation: Int, mirror: Boolean, out: Pair<Float, Float>, tex: Pair<Float, Float>) {
        val got = map(rotation, mirror, out.first, out.second)
        assertEquals("u for $out at $rotation°", tex.first, got.first, 1e-6f)
        assertEquals("v for $out at $rotation°", tex.second, got.second, 1e-6f)
    }

    @Test
    fun uprightFrameOnlyFlipsRows() {
        // The output's top-left is the source's top-left, which GL samples at v = 1.
        assertMaps(0, false, 0f to 0f, 0f to 1f)
        assertMaps(0, false, 1f to 1f, 1f to 0f)
    }

    @Test
    fun quarterTurnClockwiseMovesTopLeftToTopRight() {
        // After a clockwise turn the source's top-left corner sits at the output's top-right.
        assertMaps(90, false, 1f to 0f, 0f to 1f)
        // And the source's bottom-left at the output's top-left.
        assertMaps(90, false, 0f to 0f, 0f to 0f)
        assertMaps(270, false, 0f to 1f, 0f to 1f)
        assertMaps(180, false, 0f to 0f, 1f to 0f)
        assertMaps(-90, false, 0f to 1f, 0f to 1f)
    }

    @Test
    fun mirrorFlipsTheUprightOutput() {
        assertMaps(0, true, 0f to 0f, 1f to 1f)
        // Mirrored after turning: the output's top-left shows what the turn put at its top-right.
        assertMaps(90, true, 0f to 0f, 0f to 1f)
    }

    @Test
    fun glMatrixIsColumnMajor() {
        val m = floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f)
        assertArrayEquals(floatArrayOf(1f, 4f, 0f, 2f, 5f, 0f, 3f, 6f, 1f), LiveOrientation.toGlMat3(m), 0f)
    }

    @Test
    fun uprightSizeFollowsStreamAndRotation() {
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        // A quarter turn in the stream's own transform: column 0 maps x to y.
        val quarter = floatArrayOf(0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
        assertEquals(PxSize(1920, 1080), LiveOrientation.uprightSize(1920, 1080, identity, 0))
        assertEquals(PxSize(1080, 1920), LiveOrientation.uprightSize(1920, 1080, quarter, 0))
        assertEquals(PxSize(1080, 1920), LiveOrientation.uprightSize(1920, 1080, null, 270))
        assertEquals(PxSize(1920, 1080), LiveOrientation.uprightSize(1920, 1080, quarter, 90))
    }

    @Test
    fun trimKeepsAMinimumLengthInsideTheVideo() {
        assertEquals(0L..10_000L, VideoTrim.clamp(-5, 20_000, 10_000))
        assertEquals(9_500L..10_000L, VideoTrim.clamp(9_900, 10_000, 10_000))
        assertEquals(1_600L..2_100L, VideoTrim.clamp(2_000, 2_100, 10_000))
        assertEquals(0L..300L, VideoTrim.clamp(100, 200, 300))
        assertEquals(1_000L..10_000L, VideoEdit(startMs = 1_000).range(10_000))
    }

    @Test
    fun formatsTimes() {
        assertEquals("0:00.0", VideoTrim.format(0))
        assertEquals("1:05.3", VideoTrim.format(65_300))
        assertEquals("1:00:00", VideoTrim.format(3_600_000))
    }

    @Test
    fun neutralIgnoresWhatVideosDoNotUse() {
        assertTrue(VideoEdit().isColorNeutral)
        assertTrue(VideoEdit(Adjustments(aiDenoise = 0.5f)).isColorNeutral)
        assertFalse(VideoEdit(Adjustments(exposure = 0.3f)).isColorNeutral)
        assertFalse(VideoEdit(Adjustments(look = Look("abc", "Film", 1f))).isColorNeutral)
        // A LUT at zero strength changes nothing.
        assertTrue(VideoEdit(Adjustments(look = Look("abc", "Film", 0f))).isColorNeutral)
    }

    @Test
    fun recipeRoundTrips() {
        val edit = VideoEdit(Adjustments(contrast = 0.2f), startMs = 1_500, endMs = 9_000, removeAudio = true)
        assertEquals(edit, VideoEdit.fromJson(edit.toJson()))
    }
}
