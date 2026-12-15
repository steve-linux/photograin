// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.ExportFormat
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.ExportPreset
import io.github.steve_linux.photograin.data.ExportPresets
import io.github.steve_linux.photograin.data.MetadataGroup
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.SharpenAmount
import io.github.steve_linux.photograin.model.SharpenTarget
import io.github.steve_linux.photograin.model.Signature
import io.github.steve_linux.photograin.model.SignaturePosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportPresetTest {
    private val mine = ExportOptions(
        format = ExportFormat.WEBP,
        quality = 80,
        maxLongEdge = 2048,
        colorProfile = ColorProfile.DISPLAY_P3,
        keepLocation = true,
        dropped = setOf(MetadataGroup.CAMERA),
        iptc = IptcInfo(creator = "Stefano", copyright = "© {year} {creator}", keywords = listOf("mare")),
        sharpening = OutputSharpening(SharpenTarget.SCREEN, SharpenAmount.HIGH),
        signature = Signature(text = "Stefano Photo", position = SignaturePosition.BOTTOM_LEFT, opacity = 0.5f),
        nameTemplate = "{name}_{seq}",
    )

    @Test
    fun optionsSurviveSavingAndLoading() {
        val presets = listOf(ExportPreset("a", "Web 2048 + firma", mine))
        val back = ExportPresets.decode(ExportPresets.encode(presets))
        assertEquals(presets, back)
    }

    @Test
    fun unreadableOrOlderDataDoesNotFail() {
        assertEquals(emptyList<ExportPreset>(), ExportPresets.decode("not json"))
        assertEquals(emptyList<ExportPreset>(), ExportPresets.decode(null))
        // A preset saved before a field existed gets its default; unknown fields are skipped.
        val old = """[{"id":"x","name":"Old","options":{"format":"PNG","future":1}}]"""
        val p = ExportPresets.decode(old).single()
        assertEquals(ExportFormat.PNG, p.options.format)
        assertNull(p.options.signature)
        assertEquals(OutputSharpening(), p.options.sharpening)
    }

    @Test
    fun builtInPresetKeepsAuthorAndSignature() {
        val web = ExportPresets.BUILT_IN.first { it.id == "builtin-web" }
        val applied = web.applyTo(mine.copy(format = ExportFormat.PNG, maxLongEdge = null))
        assertEquals(ExportFormat.JPEG, applied.format)
        assertEquals(2048, applied.maxLongEdge)
        assertEquals(ColorProfile.SRGB, applied.colorProfile)
        assertEquals(SharpenTarget.SCREEN, applied.sharpening.target)
        assertEquals("{name}_web", applied.nameTemplate)
        // What the user filled in stays.
        assertEquals(mine.iptc, applied.iptc)
        assertEquals(mine.signature, applied.signature)
        assertEquals(mine.dropped, applied.dropped)
        assertTrue(web.matches(applied))
        assertFalse(web.matches(mine))
    }

    @Test
    fun savedPresetKeepsThePhotosOwnTitle() {
        val preset = ExportPreset("p", "Mine", mine)
        val current = ExportOptions(iptc = IptcInfo(title = "Cefalù", caption = "Sunset"))
        val applied = preset.applyTo(current)
        assertEquals("Cefalù", applied.iptc.title)
        assertEquals("Sunset", applied.iptc.caption)
        assertEquals("Stefano", applied.iptc.creator)
        assertEquals(mine.signature, applied.signature)
        assertTrue(preset.matches(applied))
        // A preset with its own title sets it.
        val titled = ExportPreset("t", "T", mine.copy(iptc = mine.iptc.copy(title = "Series")))
        assertEquals("Series", titled.applyTo(current).iptc.title)
    }

    @Test
    fun builtInsCoverScreenAndPaper() {
        val targets = ExportPresets.BUILT_IN.map { it.options.sharpening.target }
        assertTrue(SharpenTarget.SCREEN in targets)
        assertTrue(targets.any { it == SharpenTarget.GLOSSY || it == SharpenTarget.MATTE })
        assertTrue(ExportPresets.BUILT_IN.all { it.builtIn != null })
        assertEquals("Web 2048 + firma", ExportPresets.cleanName("  Web   2048 + firma "))
    }
}
