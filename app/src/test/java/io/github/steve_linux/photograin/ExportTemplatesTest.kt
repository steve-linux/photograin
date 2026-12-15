// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.ExportTemplates
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.NameFields
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.SharpenAmount
import io.github.steve_linux.photograin.model.SharpenTarget
import io.github.steve_linux.photograin.model.Signature
import io.github.steve_linux.photograin.model.SignaturePosition
import java.util.Calendar
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportTemplatesTest {
    private fun date(y: Int, m: Int, d: Int, h: Int = 10, min: Int = 20, s: Int = 30): Date =
        Calendar.getInstance().apply { clear(); set(y, m - 1, d, h, min, s) }.time

    private val now = date(2026, 12, 13, 21, 35, 7)

    @Test
    fun nameTokensAreFilledIn() {
        val f = NameFields("IMG_1234.jpg", now = now, taken = date(2025, 7, 1, 8, 5, 0), sequence = 7, title = "Sea", width = 2048, height = 1365)
        assertEquals("IMG_1234_web", ExportTemplates.fileName("{name}_web", f))
        assertEquals("20261213_213507", ExportTemplates.fileName("{date}_{time}", f))
        assertEquals("20250701_080500-007", ExportTemplates.fileName("{taken}-{seq}", f))
        assertEquals("Sea 2048x1365", ExportTemplates.fileName("{title} {size}", f))
    }

    @Test
    fun missingValuesFallBack() {
        // No taken date: the export's own time; no original: "photo".
        val f = NameFields(null, now = now)
        assertEquals("photo_20261213_213507", ExportTemplates.fileName("{name}_{taken}", f))
        assertEquals("photo", ExportTemplates.fileName("{name}{size}", f))
        // An original without extension keeps its whole name.
        assertEquals("scan_01", ExportTemplates.fileName("{name}", NameFields("scan_01")))
    }

    @Test
    fun unknownTokensStayAndForbiddenCharactersAreReplaced() {
        val f = NameFields("a.jpg", now = now)
        assertEquals("a_{foo}", ExportTemplates.fileName("{name}_{foo}", f))
        assertEquals("a_b_c_d", ExportTemplates.fileName("a/b:c*d", f))
        assertEquals("Summer trip", ExportTemplates.fileName("  Summer   trip.. ", f))
    }

    @Test
    fun emptyResultIsNull() {
        assertNull(ExportTemplates.fileName("{title}", NameFields("a.jpg")))
        assertNull(ExportTemplates.fileName(" ._ ", NameFields("a.jpg")))
    }

    @Test
    fun longNamesAreCut() {
        val name = ExportTemplates.fileName("x".repeat(500), NameFields("a.jpg"))!!
        assertEquals(120, name.length)
    }

    @Test
    fun textTokens() {
        assertEquals("© 2026 Stefano", ExportTemplates.expandText("© {year} {creator}", "Stefano", now))
        // No creator: no doubled space or dangling blank.
        assertEquals("© 2026", ExportTemplates.expandText("© {year} {creator}", "", now))
        assertEquals("Sea, 2026-12-13", ExportTemplates.expandText("{title}, {date}", "", now, "Sea"))
    }

    @Test
    fun iptcExpansionTrimsAndCleansKeywords() {
        val info = IptcInfo(
            title = " Sea ",
            copyright = "© {year} {creator}",
            creator = " Ann ",
            keywords = listOf(" sea", "", "sea", "Sicily "),
        ).expanded(now)
        assertEquals("Sea", info.title)
        assertEquals("Ann", info.creator)
        assertEquals("© 2026 Ann", info.copyright)
        assertEquals(listOf("sea", "Sicily"), info.keywords)
        assertEquals(listOf("travel", "sea", "Sicily"), IptcInfo.parseKeywords("travel, sea;  Sicily, , sea"))
        assertTrue(IptcInfo(keywords = listOf(" ")).isEmpty)
        assertFalse(IptcInfo(creator = "A").isEmpty)
    }

    @Test
    fun printSharpensWiderThanScreen() {
        val screen = OutputSharpening(SharpenTarget.SCREEN)
        val glossy = OutputSharpening(SharpenTarget.GLOSSY)
        val matte = OutputSharpening(SharpenTarget.MATTE)
        assertTrue(screen.sigma < glossy.sigma && glossy.sigma < matte.sigma)
        assertTrue(OutputSharpening(SharpenTarget.SCREEN, SharpenAmount.LOW).strength < screen.strength)
        assertTrue(OutputSharpening(SharpenTarget.SCREEN, SharpenAmount.HIGH).strength > screen.strength)
        assertFalse(OutputSharpening().enabled)
        assertEquals(0f, OutputSharpening().strength)
    }

    @Test
    fun signatureSitsInItsCornerInsideTheFrame() {
        val total = PxSize(2000, 1000)
        val (x, y) = Signature(position = SignaturePosition.BOTTOM_RIGHT).center(total, 400f, 60f)
        // Right edge of the text and bottom of the block stay inside, with a margin.
        assertTrue(x * 2000 + 200 < 2000 && x * 2000 + 200 > 1900)
        assertTrue(y * 1000 + 30 < 1000 && y * 1000 + 30 > 940)
        val (lx, ty) = Signature(position = SignaturePosition.TOP_LEFT).center(total, 400f, 60f)
        assertTrue(lx * 2000 - 200 > 0 && lx * 2000 - 200 < 100)
        assertTrue(ty * 1000 - 30 > 0 && ty * 1000 - 30 < 60)
        val tiled = Signature(position = SignaturePosition.TILED)
        assertTrue(tiled.toTextItem("x").tiled)
        assertFalse(Signature().toTextItem("x").tiled)
    }
}
