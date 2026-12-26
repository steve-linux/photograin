// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.BuiltInLuts
import io.github.steve_linux.photograin.model.CubeLut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BuiltInLutsTest {
    @Test
    fun everyBundledLookParsesAsA17CubeTable() {
        for (look in BuiltInLuts.ALL) {
            val file = File("src/main/assets", BuiltInLuts.assetPath(look))
            assertTrue("${file.path} is missing", file.isFile)
            val lut = CubeLut.parse(file.readText())
            assertEquals(17, lut.size)
            assertNotNull(lut.title)
            assertTrue(lut.data.all { it in 0f..1f })
        }
    }

    @Test
    fun noAssetIsLeftOutOfTheList() {
        val files = File("src/main/assets/luts").list()!!.filter { it.endsWith(".cube") }.map { it.removeSuffix(".cube") }.toSet()
        assertEquals(files, BuiltInLuts.ALL.map { it.file }.toSet())
    }

    @Test
    fun idsAreStableAndDistinctFromImportedOnes() {
        assertEquals("builtin:noir", BuiltInLuts.ALL.first { it.file == "noir" }.id)
        assertEquals(BuiltInLuts.ALL.size, BuiltInLuts.ALL.map { it.id }.toSet().size)
        val sha = "a".repeat(64)
        assertFalse(BuiltInLuts.isBuiltIn(sha))
        assertNull(BuiltInLuts.byId(sha))
        assertNull(BuiltInLuts.byId("builtin:unknown"))
    }

    @Test
    fun looksAreNotTheIdentity() {
        for (look in BuiltInLuts.ALL) {
            val lut = CubeLut.parse(File("src/main/assets", BuiltInLuts.assetPath(look)).readText())
            val mid = lut.sample(0.6f, 0.45f, 0.35f)
            val moved = kotlin.math.abs(mid[0] - 0.6f) + kotlin.math.abs(mid[1] - 0.45f) + kotlin.math.abs(mid[2] - 0.35f)
            assertTrue("${look.file} does nothing to a skin tone", moved > 0.01f)
        }
    }
}
