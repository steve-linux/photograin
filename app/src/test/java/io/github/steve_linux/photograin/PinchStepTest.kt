// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.ui.home.GRID_COLUMNS
import io.github.steve_linux.photograin.ui.home.PinchStep
import org.junit.Assert.assertEquals
import org.junit.Test

class PinchStepTest {
    @Test fun spreadingShowsFewerColumns() {
        assertEquals(1, PinchStep.of(1.3f))
        assertEquals(-1, PinchStep.of(0.75f))
        assertEquals(0, PinchStep.of(1.1f))
        assertEquals(0, PinchStep.of(0.9f))
    }

    @Test fun columnsStayInRange() {
        assertEquals(2, (GRID_COLUMNS.first - 1).coerceIn(GRID_COLUMNS))
        assertEquals(7, (GRID_COLUMNS.last + 1).coerceIn(GRID_COLUMNS))
    }
}
