// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.FocusPlan
import io.github.steve_linux.photograin.model.HdrFrame
import io.github.steve_linux.photograin.model.HdrProblem
import io.github.steve_linux.photograin.model.Similarity
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FocusPlanTest {
    private val cx = 1999.5f
    private val cy = 1499.5f

    @Test
    fun composingMatchesMappingTwice() {
        val first = Similarity(1.01f, 0.003f, 4f, -2f)
        val second = Similarity(0.995f, -0.001f, -1.5f, 3f)
        val both = first.then(second)
        for ((x, y) in listOf(0f to 0f, 3999f to 0f, 1200f to 2800f)) {
            val (mx, my) = first.map(x, y, cx, cy)
            val (ex, ey) = second.map(mx, my, cx, cy)
            val (qx, qy) = both.map(x, y, cx, cy)
            assertEquals(ex, qx, 1e-2f)
            assertEquals(ey, qy, 1e-2f)
        }
    }

    @Test
    fun chainStartsAtTheFirstFrame() {
        val step = Similarity(1.01f, 0f, 2f, 0f)
        val chain = FocusPlan.chain(listOf(step, step))
        assertEquals(3, chain.size)
        assertEquals(Similarity.IDENTITY, chain[0])
        assertEquals(step, chain[1])
        assertEquals(1.0201f, chain[2].a, 1e-5f)
        assertEquals(2.02f + 2f, chain[2].tx, 1e-4f)
    }

    @Test
    fun commonAreaCropsWhatAFrameDoesNotCover() {
        assertArrayEquals(intArrayOf(0, 0, 4000, 3000), FocusPlan.commonArea(listOf(Similarity.IDENTITY), 4000, 3000))
        // A frame magnified 5% shows less of the scene: its content reaches the first frame's
        // edges only 1 / 1.05 of the way out.
        val area = FocusPlan.commonArea(listOf(Similarity.IDENTITY, Similarity(1.05f)), 4000, 3000)!!
        val inset = area[0] / 4000f
        assertEquals((1 - 1 / 1.05f) / 2, inset, 0.002f)
        assertEquals(4000 - 2 * area[0], area[2])
        assertEquals(area[0] / 4000f, area[1] / 3000f, 0.001f)
        // A shift: the side it moves away from is lost, the rest stays.
        val shifted = FocusPlan.commonArea(listOf(Similarity(tx = 40f)), 4000, 3000)!!
        assertTrue(shifted[0] in 39..42)
        // Frames that barely overlap are not one stack.
        assertNull(FocusPlan.commonArea(listOf(Similarity(tx = 2000f)), 4000, 3000))
    }

    @Test
    fun framesAreMergedInNaturalNameOrder() {
        val names = listOf("IMG_10.jpg", "IMG_9.jpg", "img_11.JPG", null, "IMG_1.jpg")
        assertEquals(listOf(3, 4, 1, 0, 2), FocusPlan.order(names))
    }

    @Test
    fun problems() {
        val frame = HdrFrame(4000, 3000, raw = false)
        assertEquals(HdrProblem.TOO_FEW, FocusPlan.problem(listOf(frame)))
        assertEquals(HdrProblem.TOO_MANY, FocusPlan.problem(List(FocusPlan.MAX_FRAMES + 1) { frame }))
        assertEquals(HdrProblem.DIFFERENT_SHAPES, FocusPlan.problem(listOf(frame, HdrFrame(3000, 4000, raw = false))))
        assertNull(FocusPlan.problem(List(15) { frame }))
        assertEquals(1f, FocusPlan.scaleFor(listOf(frame, frame), Long.MAX_VALUE))
        assertTrue(FocusPlan.scaleFor(listOf(frame, frame), 100L shl 20) < 1f)
        assertTrue(FocusPlan.fileName("DSC_0042.ARW", dated = false) == "DSC_0042_stack.jpg")
    }
}
