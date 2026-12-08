// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import io.github.steve_linux.photograin.model.PhotoLibraryQuery.ColorLabel
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Flag
import java.util.zip.CRC32

/**
 * The rating, reject flag and color label of a photo as an XMP packet, the way Lightroom,
 * Bridge, darktable and digiKam store them (xmp:Rating, xmp:Label), and the code that puts the
 * packet where each of those programs looks for it in a JPEG, PNG, WebP or TIFF file.
 */
object XmpRating {
    private const val JPEG_XMP_ID = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val PNG_XMP_KEYWORD = "XML:com.adobe.xmp"

    /**
     * The packet, or null when there is nothing to say. A rejected photo gets rating -1, as
     * Bridge and darktable mark rejects; picks have no standard XMP property and are left out.
     */
    fun packet(rating: Int, flag: Flag, label: ColorLabel): String? {
        val stars = if (flag == Flag.REJECT) -1 else rating.coerceIn(0, 5)
        if (stars == 0 && label.xmpName == null) return null
        val attributes = buildString {
            if (stars != 0) append(" xmp:Rating=\"").append(stars).append('"')
            label.xmpName?.let { append(" xmp:Label=\"").append(it).append('"') }
        }
        // ASCII only, so it can also travel as a plain byte string; an empty "begin" means UTF-8.
        return "<?xpacket begin=\"\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>" +
            "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">" +
            "<rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:xmp=\"http://ns.adobe.com/xap/1.0/\"$attributes/>" +
            "</rdf:RDF></x:xmpmeta><?xpacket end=\"w\"?>"
    }

    /** Reads xmp:Rating and xmp:Label back from a packet, as attributes or as elements. */
    fun parse(xmp: String): Pair<Int?, ColorLabel> {
        fun value(name: String): String? =
            Regex("xmp:$name\\s*=\\s*[\"']([^\"']*)[\"']").find(xmp)?.groupValues?.get(1)
                ?: Regex("<xmp:$name>([^<]*)</xmp:$name>").find(xmp)?.groupValues?.get(1)
        return value("Rating")?.trim()?.toIntOrNull() to ColorLabel.fromXmp(value("Label"))
    }

    /**
     * [jpeg] with an APP1 XMP segment holding [packet], placed after the leading APPn segments
     * (EXIF, ICC profile) as the XMP specification asks. An XMP segment already there is replaced.
     */
    fun intoJpeg(jpeg: ByteArray, packet: String): ByteArray {
        require(jpeg.size >= 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "Not a JPEG" }
        val payload = (JPEG_XMP_ID + packet).toByteArray(Charsets.UTF_8)
        require(payload.size + 2 <= 0xFFFF) { "XMP packet too large" }
        val segment = ByteArray(payload.size + 4)
        segment[0] = 0xFF.toByte()
        segment[1] = 0xE1.toByte()
        segment[2] = ((payload.size + 2) shr 8).toByte()
        segment[3] = (payload.size + 2).toByte()
        payload.copyInto(segment, 4)

        val out = java.io.ByteArrayOutputStream(jpeg.size + segment.size)
        out.write(jpeg, 0, 2)
        var i = 2
        while (i + 4 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker !in 0xE0..0xEF) break
            val end = i + 2 + (((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF))
            if (end > jpeg.size) break
            val isXmp = marker == 0xE1 && end - (i + 4) >= JPEG_XMP_ID.length &&
                String(jpeg, i + 4, JPEG_XMP_ID.length, Charsets.ISO_8859_1) == JPEG_XMP_ID
            if (!isXmp) out.write(jpeg, i, end - i)
            i = end
        }
        out.write(segment)
        out.write(jpeg, i, jpeg.size - i)
        return out.toByteArray()
    }

    /** [png] with an uncompressed iTXt "XML:com.adobe.xmp" chunk before its image data. */
    fun intoPng(png: ByteArray, packet: String): ByteArray {
        require(png.size > 8 && png[1] == 'P'.code.toByte() && png[2] == 'N'.code.toByte()) { "Not a PNG" }
        // Keyword, then compression flag and method (none), an empty language and translated keyword.
        val data = PNG_XMP_KEYWORD.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0, 0, 0, 0) +
            packet.toByteArray(Charsets.UTF_8)
        val chunk = chunk("iTXt", data, lengthBytes = 4, littleEndian = false, crc = true)
        val out = java.io.ByteArrayOutputStream(png.size + chunk.size)
        out.write(png, 0, 8)
        var i = 8
        var written = false
        while (i + 8 <= png.size) {
            val length = be32(png, i)
            val type = String(png, i + 4, 4, Charsets.ISO_8859_1)
            val end = i + 12 + length
            if (end > png.size) break
            if (!written && (type == "IDAT" || type == "IEND")) {
                out.write(chunk)
                written = true
            }
            val oldXmp = type == "iTXt" && png.size >= i + 8 + PNG_XMP_KEYWORD.length &&
                String(png, i + 8, PNG_XMP_KEYWORD.length, Charsets.ISO_8859_1) == PNG_XMP_KEYWORD
            if (!oldXmp) out.write(png, i, end - i)
            i = end
        }
        if (i < png.size) out.write(png, i, png.size - i)
        return out.toByteArray()
    }

    /**
     * [webp] with an "XMP " chunk, or unchanged if it is a simple WebP without the extended
     * header (VP8X) that announces metadata; the exporter's EXIF always gives it one.
     */
    fun intoWebp(webp: ByteArray, packet: String): ByteArray {
        if (webp.size < 30 || String(webp, 0, 4, Charsets.ISO_8859_1) != "RIFF" ||
            String(webp, 12, 4, Charsets.ISO_8859_1) != "VP8X"
        ) {
            return webp
        }
        val out = java.io.ByteArrayOutputStream(webp.size + packet.length + 16)
        out.write(webp, 0, 12)
        var i = 12
        while (i + 8 <= webp.size) {
            val size = le32(webp, i + 4)
            val end = minOf(webp.size, i + 8 + size + (size and 1))
            if (String(webp, i, 4, Charsets.ISO_8859_1) != "XMP ") out.write(webp, i, end - i)
            i = end
        }
        out.write(chunk("XMP ", packet.toByteArray(Charsets.UTF_8), lengthBytes = 4, littleEndian = true, crc = false))
        val bytes = out.toByteArray()
        // The VP8X flags byte: bit 2 says an XMP chunk follows the image.
        bytes[20] = (bytes[20].toInt() or 0x04).toByte()
        putLe32(bytes, 4, bytes.size - 8)
        return bytes
    }

    private fun chunk(type: String, data: ByteArray, lengthBytes: Int, littleEndian: Boolean, crc: Boolean): ByteArray {
        val pad = if (!crc && data.size % 2 == 1) 1 else 0
        val out = ByteArray(lengthBytes + 4 + data.size + pad + if (crc) 4 else 0)
        val typeBytes = type.toByteArray(Charsets.ISO_8859_1)
        if (littleEndian) {
            typeBytes.copyInto(out, 0)
            putLe32(out, 4, data.size)
        } else {
            putBe32(out, 0, data.size)
            typeBytes.copyInto(out, 4)
        }
        data.copyInto(out, 8)
        if (crc) {
            val c = CRC32().apply { update(typeBytes); update(data) }.value
            putBe32(out, 8 + data.size, c.toInt())
        }
        return out
    }

    private fun be32(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or (b[o + 3].toInt() and 0xFF)

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun putBe32(b: ByteArray, o: Int, v: Int) {
        b[o] = (v ushr 24).toByte(); b[o + 1] = (v ushr 16).toByte(); b[o + 2] = (v ushr 8).toByte(); b[o + 3] = v.toByte()
    }

    private fun putLe32(b: ByteArray, o: Int, v: Int) {
        b[o] = v.toByte(); b[o + 1] = (v ushr 8).toByte(); b[o + 2] = (v ushr 16).toByte(); b[o + 3] = (v ushr 24).toByte()
    }
}
