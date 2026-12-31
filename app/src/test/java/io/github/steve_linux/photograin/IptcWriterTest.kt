// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.IptcWriter
import io.github.steve_linux.photograin.model.IptcInfo
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class IptcWriterTest {
    private val info = IptcInfo(
        title = "Tramonto a Cefalù",
        caption = "Sole & mare <sera>",
        creator = "Stefano",
        copyright = "© 2026 Stefano",
        keywords = listOf("mare", "Sicilia"),
    )

    /** IIM datasets as (record, tag) to value. */
    private fun datasets(iim: ByteArray): List<Triple<Int, Int, ByteArray>> {
        val out = ArrayList<Triple<Int, Int, ByteArray>>()
        var i = 0
        while (i < iim.size) {
            assertEquals(0x1C, iim[i].toInt() and 0xFF)
            val len = ((iim[i + 3].toInt() and 0xFF) shl 8) or (iim[i + 4].toInt() and 0xFF)
            out += Triple(iim[i + 1].toInt(), iim[i + 2].toInt() and 0xFF, iim.copyOfRange(i + 5, i + 5 + len))
            i += 5 + len
        }
        return out
    }

    /** JPEG segments before the image data as (marker, body). */
    private fun segments(jpeg: ByteArray): List<Pair<Int, ByteArray>> {
        val out = ArrayList<Pair<Int, ByteArray>>()
        var i = 2
        while (i + 4 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker == 0xDA) break
            val len = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            out += marker to jpeg.copyOfRange(i + 4, i + 2 + len)
            i += 2 + len
        }
        return out
    }

    private fun segment(marker: Int, body: ByteArray) =
        byteArrayOf(0xFF.toByte(), marker.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body

    private fun fakeJpeg(vararg extra: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(segment(0xE0, "JFIF\u0000xx".toByteArray(Charsets.ISO_8859_1)))
        out.write(segment(0xE1, "Exif\u0000\u0000II*\u0000".toByteArray(Charsets.ISO_8859_1)))
        extra.forEach { out.write(it) }
        out.write(segment(0xDB, ByteArray(65)))
        out.write(byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0, 2, 1, 2, 3, 0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    @Test
    fun xmpHasEveryFieldEscaped() {
        val xmp = IptcWriter.xmp(info)!!
        assertTrue(xmp.contains("<rdf:li xml:lang=\"x-default\">Tramonto a Cefalù</rdf:li>"))
        assertTrue(xmp.contains("Sole &amp; mare &lt;sera&gt;"))
        assertTrue(xmp.contains("<dc:creator>") && xmp.contains("<rdf:li>Stefano</rdf:li>"))
        assertTrue(xmp.contains("<dc:rights>") && xmp.contains("© 2026 Stefano"))
        assertTrue(xmp.contains("<rdf:li>mare</rdf:li>") && xmp.contains("<rdf:li>Sicilia</rdf:li>"))
        assertTrue(xmp.contains("xmpRights:Marked=\"True\""))
        assertTrue(xmp.startsWith("<?xpacket begin=") && xmp.endsWith("<?xpacket end=\"w\"?>"))
        // Fields left empty are not written at all.
        val only = IptcWriter.xmp(IptcInfo(creator = "A"))!!
        assertTrue(!only.contains("dc:title") && !only.contains("dc:rights") && !only.contains("Marked"))
        assertNull(IptcWriter.xmp(IptcInfo()))
        assertNull(IptcWriter.iim(IptcInfo()))
    }

    @Test
    fun iimDatasetsInUtf8() {
        val sets = datasets(IptcWriter.iim(info)!!)
        assertEquals(Triple(1, 90, null), sets[0].let { Triple(it.first, it.second, null) })
        assertArrayEquals(byteArrayOf(0x1B, 0x25, 0x47), sets[0].third)
        fun text(tag: Int) = sets.filter { it.first == 2 && it.second == tag }.map { String(it.third, Charsets.UTF_8) }
        assertEquals(listOf("Tramonto a Cefalù"), text(5))
        assertEquals(listOf("mare", "Sicilia"), text(25))
        assertEquals(listOf("Stefano"), text(80))
        assertEquals(listOf("© 2026 Stefano"), text(116))
        assertEquals(listOf("Sole & mare <sera>"), text(120))
    }

    @Test
    fun iimCutsLongTextOnCharacterBoundaries() {
        // "è" is two bytes: 40 of them do not fit the 32 bytes of the author field.
        val sets = datasets(IptcWriter.iim(IptcInfo(creator = "è".repeat(40)))!!)
        val author = sets.first { it.second == 80 }.third
        assertEquals(32, author.size)
        assertEquals("è".repeat(16), String(author, Charsets.UTF_8))
        assertEquals(31, IptcWriter.utf8("a" + "è".repeat(20), 32).size)
    }

    @Test
    fun jpegGetsXmpAndIptcAfterItsOwnSegments() {
        val jpeg = fakeJpeg()
        val out = IptcWriter.intoJpeg(jpeg, info)
        val segs = segments(out)
        assertEquals(listOf(0xE0, 0xE1, 0xE1, 0xED, 0xDB), segs.map { it.first })
        assertTrue(String(segs[2].second, Charsets.UTF_8).startsWith("http://ns.adobe.com/xap/1.0/\u0000<?xpacket"))
        val app13 = segs[3].second
        assertEquals("Photoshop 3.0\u00008BIM", String(app13, 0, 18, Charsets.ISO_8859_1))
        assertEquals(0x0404, ((app13[18].toInt() and 0xFF) shl 8) or (app13[19].toInt() and 0xFF))
        // The image data is untouched.
        val tail = jpeg.copyOfRange(jpeg.size - 9, jpeg.size)
        assertArrayEquals(tail, out.copyOfRange(out.size - 9, out.size))
    }

    @Test
    fun jpegOldXmpAndIptcAreReplaced() {
        val oldXmp = segment(0xE1, "http://ns.adobe.com/xap/1.0/\u0000<old/>".toByteArray(Charsets.ISO_8859_1))
        val oldIptc = segment(0xED, "Photoshop 3.0\u0000old".toByteArray(Charsets.ISO_8859_1))
        val out = IptcWriter.intoJpeg(fakeJpeg(oldXmp, oldIptc), info)
        val segs = segments(out)
        assertEquals(listOf(0xE0, 0xE1, 0xE1, 0xED, 0xDB), segs.map { it.first })
        assertTrue(segs.none { String(it.second, Charsets.ISO_8859_1).contains("<old/>") })
        // Nothing to write leaves the file as it was.
        val plain = fakeJpeg()
        assertSame(plain, IptcWriter.intoJpeg(plain, IptcInfo()))
    }

    @Test
    fun pngGetsValidITxtBeforeImageData() {
        fun chunk(type: String, data: ByteArray): ByteArray {
            val td = type.toByteArray(Charsets.ISO_8859_1) + data
            val crc = CRC32().apply { update(td) }.value.toInt()
            return be32(data.size) + td + be32(crc)
        }
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10) +
            chunk("IHDR", ByteArray(13)) + chunk("IDAT", ByteArray(10) { 7 }) + chunk("IEND", ByteArray(0))
        val out = IptcWriter.intoPng(png, info)
        val types = ArrayList<String>()
        var i = 8
        while (i + 8 <= out.size) {
            val len = ((out[i].toInt() and 0xFF) shl 24) or ((out[i + 1].toInt() and 0xFF) shl 16) or
                ((out[i + 2].toInt() and 0xFF) shl 8) or (out[i + 3].toInt() and 0xFF)
            val type = String(out, i + 4, 4, Charsets.ISO_8859_1)
            types += type
            val crc = CRC32().apply { update(out, i + 4, 4 + len) }.value.toInt()
            assertEquals(type, crc, be32At(out, i + 8 + len))
            if (type == "iTXt") {
                val text = String(out, i + 8, len, Charsets.UTF_8)
                assertTrue(text.startsWith("XML:com.adobe.xmp\u0000\u0000\u0000\u0000\u0000<?xpacket"))
                assertTrue(text.contains("Cefalù"))
            }
            i += 12 + len
        }
        assertEquals(listOf("IHDR", "iTXt", "IDAT", "IEND"), types)
    }

    @Test
    fun webpExtendedGetsXmpChunkAndFlag() {
        fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
        val vp8x = "VP8X".toByteArray(Charsets.ISO_8859_1) + le32(10) + ByteArray(10)
        val img = "VP8L".toByteArray(Charsets.ISO_8859_1) + le32(5) + ByteArray(5) + byteArrayOf(0)
        val body = "WEBP".toByteArray(Charsets.ISO_8859_1) + vp8x + img
        val webp = "RIFF".toByteArray(Charsets.ISO_8859_1) + le32(body.size) + body
        val out = IptcWriter.intoWebp(webp, info)
        assertEquals(out.size - 8, le32At(out, 4))
        assertEquals(0x04, out[20].toInt() and 0x04)
        val at = webp.size
        assertEquals("XMP ", String(out, at, 4, Charsets.ISO_8859_1))
        val size = le32At(out, at + 4)
        assertTrue(String(out, at + 8, size, Charsets.UTF_8).contains("Stefano"))
        assertEquals(out.size, at + 8 + size + (size and 1))
        // Writing again replaces the chunk instead of adding a second one.
        val again = IptcWriter.intoWebp(out, info)
        assertEquals(out.size, again.size)
        // A simple WebP cannot carry metadata and is left alone.
        val simple = "RIFF".toByteArray(Charsets.ISO_8859_1) + le32(4 + img.size) + "WEBP".toByteArray(Charsets.ISO_8859_1) + img +
            ByteArray(12)
        assertSame(simple, IptcWriter.intoWebp(simple, info))
    }

    @Test
    fun photoshopResourceIsPadded() {
        val res = IptcWriter.photoshopResources(ByteArray(5) { 1 })
        assertEquals(4 + 2 + 2 + 4 + 5 + 1, res.size)
        assertEquals(5, be32At(res, 8))
    }

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun be32At(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or
        ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
    private fun le32At(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or
        ((b[i + 2].toInt() and 0xFF) shl 16) or ((b[i + 3].toInt() and 0xFF) shl 24)

    private val aiType = "http://cv.iptc.org/newscodes/digitalsourcetype/compositeWithTrainedAlgorithmicMedia"

    @Test
    fun aiSourceIsWrittenEvenWithoutOtherMetadata() {
        val xmp = IptcWriter.xmp(IptcInfo(), aiSource = aiType)!!
        assertTrue(xmp.contains("xmlns:Iptc4xmpExt=\"http://iptc.org/std/Iptc4xmpExt/2008-02-29/\""))
        assertTrue(xmp.contains("Iptc4xmpExt:DigitalSourceType=\"$aiType\""))
        assertTrue(!IptcWriter.xmp(info)!!.contains("DigitalSourceType"))
        // A JPEG with nothing else to say still gets the XMP segment, and no IPTC-IIM.
        val segs = segments(IptcWriter.intoJpeg(fakeJpeg(), IptcInfo(), aiSource = aiType))
        assertEquals(listOf(0xE0, 0xE1, 0xE1, 0xDB), segs.map { it.first })
        assertTrue(String(segs[2].second, Charsets.UTF_8).contains(aiType))
    }

    @Test
    fun ultraHdrKeepsItsGainMapPacketAndMpfOffset() {
        val hdr = "http://ns.adobe.com/xap/1.0/\u0000<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"" +
            "http://www.w3.org/1999/02/22-rdf-syntax-ns#\"><rdf:Description rdf:about=\"\" " +
            "xmlns:hdrgm=\"http://ns.adobe.com/hdr-gain-map/1.0/\" hdrgm:Version=\"1.0\"/></rdf:RDF></x:xmpmeta>"
        val mpf = "MPF\u0000MM\u0000*".toByteArray(Charsets.ISO_8859_1)
        val jpeg = fakeJpeg(segment(0xE1, hdr.toByteArray(Charsets.UTF_8)), segment(0xE2, mpf))
        val out = IptcWriter.intoJpeg(jpeg, info, aiSource = aiType)
        val segs = segments(out)
        // New segments go before MPF, so the bytes from MPF to the end of the file stay the same.
        assertEquals(listOf(0xE0, 0xE1, 0xE1, 0xED, 0xE2, 0xDB), segs.map { it.first })
        val packet = String(segs[2].second, Charsets.UTF_8)
        assertTrue(packet.contains("hdrgm:Version=\"1.0\""))
        assertTrue(packet.contains(aiType) && packet.contains("Tramonto a Cefalù"))
        assertArrayEquals(jpeg.copyOfRange(indexOf(jpeg, mpf) - 4, jpeg.size), out.copyOfRange(indexOf(out, mpf) - 4, out.size))
    }

    private fun indexOf(b: ByteArray, part: ByteArray): Int =
        (0..b.size - part.size).first { i -> part.indices.all { b[i + it] == part[it] } }

    @Test
    fun aPlainWebpBecomesAnExtendedOne() {
        fun le32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
        // A lossy file: frame tag, start code, 640 x 480; and a lossless one of 7 x 5 with alpha.
        val lossy = byteArrayOf(0x30, 1, 0, 0x9D.toByte(), 1, 0x2A, 0x80.toByte(), 2, 0xE0.toByte(), 1, 9, 9)
        val lossless = byteArrayOf(0x2F) + le32(6 or (4 shl 14) or (1 shl 28)) + byteArrayOf(1, 2, 3, 4, 5, 6, 7)
        for ((type, data, flags, w, h) in listOf(Webp("VP8 ", lossy, 0x04, 640, 480), Webp("VP8L", lossless, 0x14, 7, 5))) {
            val plain = "RIFF".toByteArray() + le32(4 + 8 + data.size) + "WEBP".toByteArray() + type.toByteArray() + le32(data.size) + data
            val out = IptcWriter.intoWebp(plain, info)
            assertEquals(out.size - 8, le32At(out, 4))
            assertEquals("VP8X", String(out, 12, 4, Charsets.ISO_8859_1))
            assertEquals(10, le32At(out, 16))
            assertEquals(flags, out[20].toInt())
            assertEquals(w - 1, le32At(out, 24) and 0xFFFFFF)
            assertEquals(h - 1, le32At(out, 26) ushr 8)
            // The image follows unchanged, then the packet.
            assertEquals(type, String(out, 30, 4, Charsets.ISO_8859_1))
            assertTrue(data.contentEquals(out.copyOfRange(38, 38 + data.size)))
            assertEquals("XMP ", String(out, 38 + data.size, 4, Charsets.ISO_8859_1))
        }
    }

    private data class Webp(val type: String, val data: ByteArray, val flags: Int, val width: Int, val height: Int)
}
