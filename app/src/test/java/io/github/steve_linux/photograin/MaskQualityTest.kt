// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.MaskQuality
import io.github.steve_linux.photograin.model.ModelPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MaskQualityTest {
    @Test
    fun theChosenQualityRunsWhenItsModelIsUsable() {
        assertEquals(MaskQuality.HIGH, MaskQuality.choose(MaskQuality.HIGH) { true })
        assertEquals(MaskQuality.MEDIUM, MaskQuality.choose(MaskQuality.MEDIUM) { true })
        assertEquals(MaskQuality.LIGHT, MaskQuality.choose(MaskQuality.LIGHT) { true })
    }

    @Test
    fun aMissingPackFallsToTheNextOneDown() {
        assertEquals(MaskQuality.MEDIUM, MaskQuality.choose(MaskQuality.HIGH) { it != MaskQuality.HIGH })
        assertEquals(MaskQuality.LIGHT, MaskQuality.choose(MaskQuality.HIGH) { false })
        assertEquals(MaskQuality.LIGHT, MaskQuality.choose(MaskQuality.MEDIUM) { it == MaskQuality.HIGH })
    }

    @Test
    fun onlyTheModelsUpToTheChoiceAreLookedAt() {
        val asked = mutableListOf<MaskQuality>()
        MaskQuality.choose(MaskQuality.MEDIUM) { asked += it; false }
        assertEquals(listOf(MaskQuality.MEDIUM), asked)
        asked.clear()
        // The best one is asked first, and the search stops there.
        MaskQuality.choose(MaskQuality.HIGH) { asked += it; true }
        assertEquals(listOf(MaskQuality.HIGH), asked)
    }

    @Test
    fun theNewPacksAreKnown() {
        for (pack in listOf(ModelPack.BIREFNET, ModelPack.SAM2_TINY, ModelPack.SAM2_SMALL)) {
            assertTrue(pack in ModelPack.all)
            assertEquals(pack, ModelPack.bySha256(pack.sha256))
        }
        assertEquals(5, ModelPack.SAM2_SMALL.files.size)
    }
}
