// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.IptcWriter
import io.github.steve_linux.photograin.data.XmpRating
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.XmpSidecar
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
import org.junit.Assert.assertSame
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

    private fun marks(rating: Int, flag: Flag, label: ColorLabel) = XmpRating.of(rating, flag, label)

    @Test
    fun packetCarriesRatingAndLabel() {
        assertNull(marks(0, Flag.NONE, ColorLabel.NONE))
        assertNull(marks(0, Flag.PICK, ColorLabel.NONE))
        assertNull(IptcWriter.xmp(IptcInfo(), null))
        val packet = IptcWriter.xmp(IptcInfo(), marks(4, Flag.PICK, ColorLabel.YELLOW))!!
        assertTrue(packet.contains("xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\""))
        assertEquals(4 to ColorLabel.YELLOW, XmpRating.parse(packet))
        assertEquals(-1 to ColorLabel.NONE, XmpRating.parse(IptcWriter.xmp(IptcInfo(), marks(3, Flag.REJECT, ColorLabel.NONE))!!))
        assertEquals(null to ColorLabel.PURPLE, XmpRating.parse(IptcWriter.xmp(IptcInfo(), marks(0, Flag.NONE, ColorLabel.PURPLE))!!))
        assertEquals(2 to ColorLabel.RED, XmpRating.parse("<xmp:Rating>2</xmp:Rating><xmp:Label>Red</xmp:Label>"))
        // Rating and label share the packet with what the export dialog adds.
        val both = IptcWriter.xmp(IptcInfo(title = "Mare", keywords = listOf("estate")), marks(5, Flag.NONE, ColorLabel.GREEN))!!
        assertTrue(both.contains("<rdf:li xml:lang=\"x-default\">Mare</rdf:li>") && both.contains("<rdf:li>estate</rdf:li>"))
        assertEquals(5 to ColorLabel.GREEN, XmpRating.parse(both))
    }

    @Test
    fun jpegGetsOneXmpSegmentAfterExif() {
        val exif = byteArrayOf(0xFF.toByte(), 0xE1.toByte(), 0, 8) + "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1)
        val image = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3, 0xFF.toByte(), 0xD9.toByte())
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + exif + image
        val once = IptcWriter.intoJpeg(jpeg, IptcInfo(), marks(5, Flag.NONE, ColorLabel.RED))
        val twice = IptcWriter.intoJpeg(once, IptcInfo(), marks(1, Flag.NONE, ColorLabel.BLUE))
        assertArrayEquals(jpeg.copyOfRange(0, 2 + exif.size), once.copyOfRange(0, 2 + exif.size))
        assertEquals(0xE1, once[2 + exif.size + 1].toInt() and 0xFF)
        assertArrayEquals(image, once.copyOfRange(once.size - image.size, once.size))
        assertEquals(5 to ColorLabel.RED, XmpRating.parse(String(once, Charsets.UTF_8)))
        // A second export of the same file replaces the segment instead of adding one.
        val again = String(twice, Charsets.ISO_8859_1)
        assertEquals(1, Regex("xap/1\\.0/\u0000").findAll(again).count())
        assertEquals(1 to ColorLabel.BLUE, XmpRating.parse(again))
        // Without IPTC fields nor marks the file is left as it was.
        assertSame(jpeg, IptcWriter.intoJpeg(jpeg, IptcInfo(), null))
    }

    @Test
    fun pngAndWebpCarryTheMarks() {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val t = type.toByteArray(Charsets.ISO_8859_1)
            val crc = CRC32().apply { update(t); update(data) }.value.toInt()
            return be(data.size) + t + data + be(crc)
        }
        val signature = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
        val png = signature + chunk("IHDR", ByteArray(13)) + chunk("IDAT", byteArrayOf(1, 2, 3)) + chunk("IEND", ByteArray(0))
        val outPng = IptcWriter.intoPng(png, IptcInfo(), marks(3, Flag.NONE, ColorLabel.GREEN))
        assertEquals(3 to ColorLabel.GREEN, XmpRating.parse(String(outPng, Charsets.UTF_8)))

        fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val vp8x = "VP8X".toByteArray() + le(10) + ByteArray(10)
        val img = "VP8 ".toByteArray() + le(3) + byteArrayOf(1, 2, 3, 0)
        val body = "WEBP".toByteArray() + vp8x + img
        val webp = "RIFF".toByteArray() + le(body.size) + body
        val outWebp = IptcWriter.intoWebp(webp, IptcInfo(), marks(2, Flag.NONE, ColorLabel.NONE))
        assertEquals(0x04, outWebp[20].toInt() and 0x04)
        assertEquals(2 to ColorLabel.NONE, XmpRating.parse(String(outWebp, Charsets.UTF_8)))
    }

    @Test
    fun sidecarKeepsTheLabel() {
        val sidecar = XmpSidecar(rating = 3, label = ColorLabel.PURPLE)
        assertEquals(sidecar, XmpSidecar.read(sidecar.write()))
        assertEquals(XmpSidecar(), XmpSidecar.read(XmpSidecar().write()))
        val lightroom = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
            <rdf:Description rdf:about="" xmlns:xmp="http://ns.adobe.com/xap/1.0/"><xmp:Label>Yellow</xmp:Label></rdf:Description>
            </rdf:RDF></x:xmpmeta>"""
        assertEquals(ColorLabel.YELLOW, XmpSidecar.read(lightroom).label)
    }

    private fun be(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
    private fun int(b: ByteArray, o: Int) =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)
}
