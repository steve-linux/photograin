// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.XmpRating
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.ColorLabel
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Entry
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Flag
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.FlagFilter
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.LabelFilter
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Sort
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Status
import io.github.steve_linux.photograin.model.SyncedPhoto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.CRC32

class ColorLabelTest {
    private val entries = listOf(
        Entry("1", "a.jpg", "", 3, true, Flag.PICK, label = ColorLabel.RED),
        Entry("2", "b.jpg", "", 0, false, label = ColorLabel.GREEN),
        Entry("3", "c.jpg", "", 5, true),
        Entry("4", "d.jpg", "", 4, false, Flag.PICK, label = ColorLabel.RED),
        Entry("5", "e.jpg", "", 1, false, label = ColorLabel.PURPLE),
    )

    private fun find(labels: LabelFilter, minimum: Int = 0, flags: FlagFilter = FlagFilter.ALL) =
        PhotoLibraryQuery.apply(entries, "", minimum, Status.ALL, Sort.RECENT, flags, labels).map { it.key }

    @Test
    fun filtersByOneOrMoreLabels() {
        assertEquals(listOf("1", "2", "3", "4", "5"), find(LabelFilter.ALL))
        assertEquals(listOf("1", "4"), find(LabelFilter.of(ColorLabel.RED)))
        assertEquals(listOf("1", "2", "4"), find(LabelFilter.of(ColorLabel.RED, ColorLabel.GREEN)))
        assertEquals(listOf("3"), find(LabelFilter.of(ColorLabel.NONE)))
        assertEquals(listOf("3", "5"), find(LabelFilter.of(ColorLabel.NONE, ColorLabel.PURPLE)))
        assertEquals(emptyList<String>(), find(LabelFilter.of(ColorLabel.BLUE)))
    }

    @Test
    fun labelsComposeWithStarsAndFlags() {
        assertEquals(listOf("4"), find(LabelFilter.of(ColorLabel.RED), minimum = 4))
        assertEquals(listOf("1", "4"), find(LabelFilter.of(ColorLabel.RED, ColorLabel.GREEN), flags = FlagFilter.PICKED))
    }

    @Test
    fun toggling() {
        val f = LabelFilter.ALL.toggled(ColorLabel.BLUE).toggled(ColorLabel.YELLOW)
        assertTrue(ColorLabel.BLUE in f && ColorLabel.YELLOW in f)
        assertEquals(LabelFilter.of(ColorLabel.YELLOW), f.toggled(ColorLabel.BLUE))
        assertTrue(f.toggled(ColorLabel.BLUE).toggled(ColorLabel.YELLOW).isAll)
    }

    @Test
    fun xmpNamesAreLightroomsAndRoundTrip() {
        assertEquals(listOf("Red", "Yellow", "Green", "Blue", "Purple"), ColorLabel.entries.mapNotNull { it.xmpName })
        for (label in ColorLabel.entries) assertEquals(label, ColorLabel.fromXmp(label.xmpName))
        assertEquals(ColorLabel.GREEN, ColorLabel.fromXmp(" green "))
        assertEquals(ColorLabel.NONE, ColorLabel.fromXmp("Approved"))
    }

    @Test
    fun syncKeepsTheLabelSetOnEitherSide() {
        val mine = SyncedPhoto("f", "a.jpg", 1, rating = 2)
        val theirs = SyncedPhoto("f", "a.jpg", 1, label = ColorLabel.BLUE)
        assertEquals(ColorLabel.BLUE, mine.mergedWith(theirs).label)
        assertEquals(ColorLabel.RED, mine.copy(label = ColorLabel.RED).mergedWith(theirs).label)
    }

    @Test
    fun packetCarriesRatingAndLabel() {
        assertNull(XmpRating.packet(0, Flag.NONE, ColorLabel.NONE))
        assertNull(XmpRating.packet(0, Flag.PICK, ColorLabel.NONE))
        val packet = XmpRating.packet(4, Flag.PICK, ColorLabel.YELLOW)!!
        assertTrue(packet.all { it.code < 128 })
        assertEquals(4 to ColorLabel.YELLOW, XmpRating.parse(packet))
        assertEquals(-1 to ColorLabel.NONE, XmpRating.parse(XmpRating.packet(3, Flag.REJECT, ColorLabel.NONE)!!))
        assertEquals(null to ColorLabel.PURPLE, XmpRating.parse(XmpRating.packet(0, Flag.NONE, ColorLabel.PURPLE)!!))
        assertEquals(2 to ColorLabel.RED, XmpRating.parse("<xmp:Rating>2</xmp:Rating><xmp:Label>Red</xmp:Label>"))
    }

    @Test
    fun jpegGetsOneXmpSegmentAfterExif() {
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 8) + "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        val image = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + image
        val packet = XmpRating.packet(5, Flag.NONE, ColorLabel.RED)!!
        val once = XmpRating.intoJpeg(jpeg, packet)
        val twice = XmpRating.intoJpeg(once, XmpRating.packet(1, Flag.NONE, ColorLabel.BLUE)!!)
        // SOI, then EXIF untouched, then XMP, then the image data untouched.
        assertArrayEquals(jpeg.copyOfRange(0, 2 + exif.size), once.copyOfRange(0, 2 + exif.size))
        assertEquals(0xE1, once[2 + exif.size + 1].toInt() and 0xFF)
        val text = String(once, Charsets.ISO_8859_1)
        assertTrue(text.contains("http://ns.adobe.com/xap/1.0/\u0000<?xpacket"))
        assertArrayEquals(image, once.copyOfRange(once.size - image.size, once.size))
        val length = ((once[2 + exif.size + 2].toInt() and 0xFF) shl 8) or (once[2 + exif.size + 3].toInt() and 0xFF)
        assertEquals(once.size - image.size - (2 + exif.size + 2), length)
        // A second export of the same file replaces the segment instead of adding one.
        val again = String(twice, Charsets.ISO_8859_1)
        assertEquals(1, Regex("xap/1\\.0/\u0000").findAll(again).count())
        assertEquals(1 to ColorLabel.BLUE, XmpRating.parse(again))
    }

    @Test
    fun pngGetsAValidITxtChunkBeforeTheImageData() {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val t = type.toByteArray(Charsets.ISO_8859_1)
            val crc = CRC32().apply { update(t); update(data) }.value.toInt()
            return be(data.size) + t + data + be(crc)
        }
        val signature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        val png = signature + chunk("IHDR", ByteArray(13)) + chunk("IDAT", byteArrayOf(1, 2, 3)) + chunk("IEND", ByteArray(0))
        val out = XmpRating.intoPng(png, XmpRating.packet(3, Flag.NONE, ColorLabel.GREEN)!!)
        // Walk the chunks, checking every CRC, and note their order.
        val types = ArrayList<String>()
        var i = 8
        while (i < out.size) {
            val length = int(out, i)
            val type = String(out, i + 4, 4, Charsets.ISO_8859_1)
            val crc = CRC32().apply { update(out, i + 4, 4 + length) }.value.toInt()
            assertEquals("CRC of $type", crc, int(out, i + 8 + length))
            types += type
            i += 12 + length
        }
        assertEquals(listOf("IHDR", "iTXt", "IDAT", "IEND"), types)
        assertEquals(3 to ColorLabel.GREEN, XmpRating.parse(String(out, Charsets.ISO_8859_1)))
    }

    @Test
    fun webpGetsAnXmpChunkAndItsFlag() {
        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val vp8x = "VP8X".toByteArray() + le(10) + ByteArray(10)
        val image = "VP8 ".toByteArray() + le(3) + byteArrayOf(1, 2, 3, 0)
        val body = "WEBP".toByteArray() + vp8x + image
        val webp = "RIFF".toByteArray() + le(body.size) + body
        val out = XmpRating.intoWebp(webp, XmpRating.packet(2, Flag.NONE, ColorLabel.NONE)!!)
        assertEquals(0x04, out[20].toInt() and 0x04)
        assertEquals(out.size - 8, out[4].toInt() and 0xFF or ((out[5].toInt() and 0xFF) shl 8))
        assertTrue(String(out, Charsets.ISO_8859_1).contains("XMP "))
        assertEquals(2 to ColorLabel.NONE, XmpRating.parse(String(out, Charsets.ISO_8859_1)))
        // A simple WebP has nowhere to announce metadata and is left alone.
        val simple = "RIFF".toByteArray() + le(4 + image.size) + "WEBP".toByteArray() + image + ByteArray(12)
        assertArrayEquals(simple, XmpRating.intoWebp(simple, "x"))
    }

    private fun be(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun int(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}
