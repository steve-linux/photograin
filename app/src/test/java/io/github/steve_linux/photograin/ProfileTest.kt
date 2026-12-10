// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.Profile
import io.github.steve_linux.photograin.model.Profiles
import io.github.steve_linux.photograin.model.ToolGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ProfileTest {
    @Test
    fun defaultProfileHasNoTable() {
        assertNull(Profiles.lut(Profiles.DEFAULT))
        assertFalse(Profile().isActive)
        assertNull(Profiles.lut("no-such-profile"))
    }

    @Test
    fun everyProfileBakesAndKeepsBlackAndWhite() {
        for (p in Profiles.BUILT_IN.filter { it.id != Profiles.DEFAULT }) {
            val lut = Profiles.lut(p.id)!!
            val black = lut.sample(0f, 0f, 0f)
            val white = lut.sample(1f, 1f, 1f)
            // Faded looks lift black and lower white a little, never more.
            assertTrue(p.id, black.all { it < 0.12f })
            assertTrue(p.id, white.all { it > 0.85f })
        }
    }

    @Test
    fun monochromeProfilesAreGray() {
        for (p in Profiles.BUILT_IN.filter { it.monochrome && it.id != "sepia" }) {
            val c = Profiles.lut(p.id)!!.sample(0.8f, 0.3f, 0.2f)
            assertTrue(p.id, abs(c[0] - c[1]) < 0.01f && abs(c[1] - c[2]) < 0.01f)
        }
    }

    @Test
    fun vividSaturatesAndNeutralSoftens() {
        val orange = floatArrayOf(0.8f, 0.4f, 0.2f)
        fun spread(c: FloatArray) = c.max() - c.min()
        val vivid = Profiles.lut("vivid")!!.sample(orange[0], orange[1], orange[2])
        val neutral = Profiles.lut("neutral")!!.sample(orange[0], orange[1], orange[2])
        assertTrue(spread(vivid) > spread(orange))
        assertTrue(spread(neutral) < spread(orange))
        // Mid gray stays gray.
        val gray = Profiles.lut("vivid")!!.sample(0.5f, 0.5f, 0.5f)
        assertTrue(abs(gray[0] - gray[2]) < 0.01f)
    }

    @Test
    fun profileIsSavedAndMarksTheLooksPanel() {
        val edit = EditState(adjustments = Adjustments(profile = Profile(id = "landscape", amount = 1.4f)))
        assertEquals(edit, EditState.fromJson(edit.toJson()))
        assertTrue(ToolGroup.LOOK in EditedTools.of(edit))
        assertFalse(ToolGroup.LOOK in EditedTools.of(EditState()))
    }
}
