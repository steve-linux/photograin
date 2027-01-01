// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.AdjustmentGroup
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.ArtStyle
import io.github.steve_linux.photograin.model.CopiedAdjustments
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.VideoAdjustments
import io.github.steve_linux.photograin.ui.editor.StyleKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtStyleTest {
    @Test
    fun stylesAreReadBackByTheirId() {
        for (style in ArtStyle.entries) assertSame(style, ArtStyle.byId(style.id))
        assertNull(ArtStyle.byId(""))
        assertNull(ArtStyle.byId("a style of a later version"))
        assertEquals(ArtStyle.entries.size, ArtStyle.entries.map { it.id }.toSet().size)
    }

    @Test
    fun onlyTheFiltersNeedNoPack() {
        val filters = ArtStyle.entries.filter { it.kind == ArtStyle.Kind.FILTER }
        assertEquals(listOf("comic", "popart", "pixel", "watercolor", "oil"), filters.map { it.id })
        for (style in filters) {
            assertFalse(style.needsPack)
            assertNull(style.model)
            assertTrue(style.hasOptions)
        }
        // Each filter has its own number in stylizer.h.
        assertEquals(listOf(0, 1, 2, 3, 4), filters.map { it.filter })
        for (style in ArtStyle.entries - filters.toSet()) {
            assertTrue(style.needsPack)
            assertFalse(style.hasOptions)
            assertEquals(ArtStyle.Mapping.GUIDED, style.mapping)
            assertTrue(style.model in ModelPack.STYLES.files)
            style.head?.let { assertTrue(it in ModelPack.STYLES.files) }
        }
    }

    @Test
    fun thePackHoldsEveryFileOnce() {
        val files = ModelPack.STYLES.files
        assertEquals(files.size, files.toSet().size)
        assertTrue(
            files.containsAll(
                listOf("dct.ncnn.param", "fns.ncnn.param", "ast.ncnn.param", ArtStyle.HEAD_MASK, ArtStyle.CODE_PARAM, ArtStyle.CODE_MODEL),
            ),
        )
        assertSame(ModelPack.STYLES, ModelPack.bySha256(ModelPack.STYLES.sha256))
        assertSame(ModelPack.STYLES, ModelPack.bySize(ModelPack.STYLES.bytes))
    }

    @Test
    fun presetsKeepTheStyleAndCopyingTheLooksTakesIt() {
        val current = Adjustments(artStyle = ArtStyle.ANIME.id, artStyleAmount = 0.5f)
        val applied = Preset.BUILT_IN.first { it.adjustments != Adjustments() }.applyTo(current)
        assertEquals(ArtStyle.ANIME.id, applied.artStyle)
        assertEquals(0.5f, applied.artStyleAmount)
        val copied = CopiedAdjustments(current, setOf(AdjustmentGroup.LOOK)).applyTo(Adjustments())
        assertEquals(ArtStyle.ANIME.id, copied.artStyle)
        assertEquals("", CopiedAdjustments(current, setOf(AdjustmentGroup.LIGHT)).applyTo(Adjustments()).artStyle)
    }

    @Test
    fun videosHaveNoStyle() {
        assertEquals("", VideoAdjustments.sanitize(Adjustments(artStyle = ArtStyle.COMIC.id)).artStyle)
    }

    @Test
    fun onlyTheSlidersOfTheFiltersChangeWhatIsWorkedOut() {
        assertNull(StyleKey.of(Adjustments()))
        val anime = Adjustments(artStyle = ArtStyle.ANIME.id)
        assertEquals(StyleKey.of(anime), StyleKey.of(anime.copy(artStyleA = 0.1f, artStyleAmount = 0.3f)))
        val comic = Adjustments(artStyle = ArtStyle.COMIC.id)
        assertFalse(StyleKey.of(comic) == StyleKey.of(comic.copy(artStyleA = 0.1f)))
        val oil = Adjustments(artStyle = ArtStyle.OIL.id)
        assertFalse(StyleKey.of(oil) == StyleKey.of(oil.copy(artStyleB = 0.9f)))
    }

    @Test
    fun pixelArtKeepsItsBlocksSharp() {
        assertEquals(ArtStyle.Mapping.NEAREST, ArtStyle.PIXEL_ART.mapping)
        assertEquals(ArtStyle.Mapping.GUIDED, ArtStyle.COMIC.mapping)
    }

    @Test
    fun theStyleOfAPictureIsKeptAsItsCode() {
        val code = FloatArray(ArtStyle.CODE_SIZE) { it * 0.25f - 7f }
        val text = ArtStyle.encodeCode(code)
        assertTrue(code.contentEquals(ArtStyle.decodeCode(text)))
        assertNull(ArtStyle.decodeCode(""))
        assertNull(ArtStyle.decodeCode("not a code"))
        assertNull(ArtStyle.decodeCode(ArtStyle.encodeCode(FloatArray(ArtStyle.CODE_SIZE)).dropLast(4)))
        // Without a picture the style is not worked out; with one, its code is part of the key.
        val none = Adjustments(artStyle = ArtStyle.FROM_IMAGE.id)
        assertNull(ArtStyle.of(none))
        assertNull(StyleKey.of(none))
        val chosen = none.copy(artStyleCode = text)
        assertSame(ArtStyle.FROM_IMAGE, ArtStyle.of(chosen))
        val other = chosen.copy(artStyleCode = ArtStyle.encodeCode(FloatArray(ArtStyle.CODE_SIZE)))
        assertFalse(StyleKey.of(chosen) == StyleKey.of(other))
        // Presets keep it and copying the looks takes it, as the other styles.
        val applied = Preset.BUILT_IN.first { it.adjustments != Adjustments() }.applyTo(chosen)
        assertEquals(text, applied.artStyleCode)
        assertEquals(text, CopiedAdjustments(chosen, setOf(AdjustmentGroup.LOOK)).applyTo(Adjustments()).artStyleCode)
    }
}
