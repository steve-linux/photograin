// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.AiDisclosure
import io.github.steve_linux.photograin.model.BrushStroke
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.RetouchSpot
import io.github.steve_linux.photograin.model.RetouchType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.PI

class AiDisclosureTest {
    private fun removal(vararg strokes: BrushStroke) =
        RetouchSpot(type = RetouchType.REMOVE, x = 0.5f, y = 0.5f, sourceX = 0.5f, sourceY = 0.5f, radius = 0.1f, strokes = strokes.toList())

    @Test
    fun shareMatchesThePaintedArea() {
        // A dot of radius 0.1 long edges on a square: pi * 0.01 of the photo.
        val share = AiDisclosure.generatedShare(listOf(removal(BrushStroke(listOf(0.5f, 0.5f), radius = 0.1f))), 3000, 3000)
        assertEquals(PI * 0.01, share, 0.004)
    }

    @Test
    fun overlappingStrokesCountOnce() {
        val dot = BrushStroke(listOf(0.5f, 0.5f), radius = 0.1f)
        val one = AiDisclosure.generatedShare(listOf(removal(dot)), 4000, 3000)
        val twice = AiDisclosure.generatedShare(listOf(removal(dot), removal(dot)), 4000, 3000)
        assertEquals(one, twice, 1e-9)
    }

    @Test
    fun onlySubstantialGenerativeChangesAreDeclared() {
        val small = BrushStroke(listOf(0.3f, 0.3f), radius = 0.02f)
        val big = BrushStroke(listOf(0.2f, 0.5f, 0.8f, 0.5f), radius = 0.1f)
        assertNull(AiDisclosure.sourceType(EditState(), 4000, 3000))
        assertNull(AiDisclosure.sourceType(EditState(retouch = listOf(removal(small))), 4000, 3000))
        assertEquals(
            AiDisclosure.COMPOSITE_WITH_AI,
            AiDisclosure.sourceType(EditState(retouch = listOf(removal(big))), 4000, 3000),
        )
        // Heal and clone copy the photo's own pixels: not generative, whatever their size.
        val heal = RetouchSpot(type = RetouchType.HEAL, x = 0.5f, y = 0.5f, sourceX = 0.2f, sourceY = 0.2f, radius = 0.3f)
        assertNull(AiDisclosure.sourceType(EditState(retouch = listOf(heal)), 4000, 3000))
    }
}
