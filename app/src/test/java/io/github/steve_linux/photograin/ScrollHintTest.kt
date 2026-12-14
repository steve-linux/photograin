// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.ui.components.peekItemWidth
import org.junit.Assert.assertEquals
import org.junit.Test

class ScrollHintTest {
    @Test
    fun tabsThatFitShareTheWidth() {
        assertEquals(100f, peekItemWidth(400.dp, 112.dp, 4).value, 0.01f)
    }

    @Test
    fun lastVisibleTabIsCutInHalf() {
        val available = 336.dp
        val width = peekItemWidth(available, 112.dp, 6)
        val visible = available.value / width.value
        // Some whole tabs plus half of the next one.
        assertEquals(0.5f, visible - visible.toInt(), 0.01f)
        // Stays close to the preferred width.
        assertEquals(112f, width.value, 112f / 3f)
    }

    @Test
    fun narrowRowStillShowsOneAndAHalf() {
        val width = peekItemWidth(120.dp, 112.dp, 5)
        assertEquals(80f, width.value, 0.01f)
    }
}
