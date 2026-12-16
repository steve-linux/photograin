// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.DenoiseBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun theModelTilesAreCountedAsTheNativeCodeDoes() {
        assertEquals(1, DenoiseBlocks.modelTiles(100))
        assertEquals(1, DenoiseBlocks.modelTiles(256))
        // Origins 0 and 1 (= 257 - 256).
        assertEquals(2, DenoiseBlocks.modelTiles(257))
        // Origins 0, 208, ..., 1248 and 1344: 8 of them.
        assertEquals(8, DenoiseBlocks.modelTiles(1600))
        assertEquals(40, DenoiseBlocks.modelTiles(1600, 1066))
        // One block with no context beyond the photo: the same tiles.
        assertEquals(40, DenoiseBlocks.photoTiles(1600, 1066))
    }

    @Test
    fun aSmallPhotoSharesItsBlocksWithThePreview() {
        // A 1.7 MP photo: its 1280-pixel copy takes 24 tiles, the whole photo 40.
        val copy = DenoiseBlocks.modelTiles(1280, 853)
        assertEquals(24, copy)
        assertTrue(DenoiseBlocks.sharePreview(1600, 1066, copy))
        // A 12 MP photo takes many times its copy: the preview stays on the copy.
        assertFalse(DenoiseBlocks.sharePreview(4000, 3000, DenoiseBlocks.modelTiles(1280, 960)))
    }
}
