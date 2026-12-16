// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.DenoiseBlocks
import org.junit.Assert.assertEquals
import org.junit.Test

class DenoiseBlocksTest {
    private val size = DenoiseBlocks.SIZE
    private val context = DenoiseBlocks.CONTEXT

    @Test
    fun theBlocksCoverThePhotoOnce() {
        val decoded = 2 * size + 100
        assertEquals(3, DenoiseBlocks.count(decoded))
        assertEquals(0 until size, DenoiseBlocks.span(0, decoded))
        assertEquals(size until 2 * size, DenoiseBlocks.span(1, decoded))
        assertEquals(2 * size until decoded, DenoiseBlocks.span(2, decoded))
    }

    @Test
    fun aRegionTakesTheBlocksItTouches() {
        val decoded = 3 * size
        assertEquals(0..0, DenoiseBlocks.covering(0, size, decoded))
        assertEquals(0..1, DenoiseBlocks.covering(size - 1, size + 1, decoded))
        assertEquals(0..2, DenoiseBlocks.covering(size - 10, 2 * size + 10, decoded))
        // Past the edge, the last block.
        assertEquals(2..2, DenoiseBlocks.covering(3 * size - 5, 3 * size + 20, decoded))
    }

    @Test
    fun theContextStopsAtTheEdges() {
        val decoded = size + 500
        assertEquals(0 until size + context, DenoiseBlocks.withContext(0, decoded))
        assertEquals(size - context until decoded, DenoiseBlocks.withContext(1, decoded))
        assertEquals(0 until 300, DenoiseBlocks.withContext(0, 300))
    }
}
