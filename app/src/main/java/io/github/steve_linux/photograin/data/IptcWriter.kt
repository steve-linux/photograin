// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import io.github.steve_linux.photograin.model.IptcInfo
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * Writes [IptcInfo] the two ways readers look for it: an XMP packet (Dublin Core, as Lightroom,
 * darktable and photo sites read it) and, in JPEG and TIFF, the older IPTC-IIM record that some
 * agencies and newspaper systems still require. Works on encoded file bytes, so it needs no codec.
 */
object IptcWriter {
    private const val XMP_JPEG_HEADER = "http://ns.adobe.com/xap/1.0/\u0000"
    private const val PHOTOSHOP_HEADER = "Photoshop 3.0\u0000"
    private const val MPF_HEADER = "MPF\u0000"
    private const val GAIN_MAP_NAMESPACE = "http://ns.adobe.com/hdr-gain-map/1.0/"
    private const val IPTC_EXT_NAMESPACE = "http://iptc.org/std/Iptc4xmpExt/2008-02-29/"

    /** Largest XMP packet a single JPEG segment holds. */
    private const val MAX_JPEG_XMP = 65502 - 29

    /**
     * An XMP packet with the non-empty fields of [info] and the photo's rating and color label
     * ([marks]), and the IPTC digital source type ([aiSource], see AiDisclosure) when generative
     * AI made part of it; null when there is nothing to write.
     */
    fun xmp(info: IptcInfo, marks: XmpRating? = null, aiSource: String? = null): String? {
        if (info.isEmpty && marks == null && aiSource == null) return null
        val sb = StringBuilder()
        sb.append("<?xpacket begin=\"\uFEFF\" id=\"W5M0MpCehiHzreSzNTczkc9d\"?>\n")
        sb.append("<x:xmpmeta xmlns:x=\"adobe:ns:meta/\" x:xmptk=\"Photograin\">\n")
        sb.append(" <rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">\n")
        sb.append("  <rdf:Description rdf:about=\"\"\n")
        sb.append("    xmlns:dc=\"http://purl.org/dc/elements/1.1/\"\n")
        sb.append("    xmlns:photoshop=\"http://ns.adobe.com/photoshop/1.0/\"\n")
        sb.append("    xmlns:xmpRights=\"http://ns.adobe.com/xap/1.0/rights/\"")
        if (marks != null) sb.append("\n    xmlns:xmp=\"").append(XmpRating.NAMESPACE).append('"').append(marks.attributes("    "))
        if (aiSource != null) {
            sb.append("\n    xmlns:Iptc4xmpExt=\"").append(IPTC_EXT_NAMESPACE).append('"')
            sb.append("\n    Iptc4xmpExt:DigitalSourceType=\"").append(escape(aiSource)).append('"')
        }
        if (info.copyright.isNotBlank()) sb.append("\n    xmpRights:Marked=\"True\"")
        if (info.title.isNotBlank()) sb.append("\n    photoshop:Headline=\"").append(escape(info.title)).append('"')
        sb.append(">\n")
        fun alt(tag: String, value: String) {
            if (value.isBlank()) return
            sb.append("   <").append(tag).append(">\n    <rdf:Alt>\n     <rdf:li xml:lang=\"x-default\">")
                .append(escape(value)).append("</rdf:li>\n    </rdf:Alt>\n   </").append(tag).append(">\n")
        }
        fun list(tag: String, kind: String, values: List<String>) {
            if (values.isEmpty()) return
            sb.append("   <").append(tag).append(">\n    <rdf:").append(kind).append(">\n")
            for (v in values) sb.append("     <rdf:li>").append(escape(v)).append("</rdf:li>\n")
            sb.append("    </rdf:").append(kind).append(">\n   </").append(tag).append(">\n")
        }
        alt("dc:title", info.title)
        alt("dc:description", info.caption)
        list("dc:creator", "Seq", listOfNotNull(info.creator.takeIf { it.isNotBlank() }))
        alt("dc:rights", info.copyright)
        list("dc:subject", "Bag", info.keywords)
        sb.append("  </rdf:Description>\n </rdf:RDF>\n</x:xmpmeta>\n")
        // Room for editors to grow the packet in place.
        repeat(20) { sb.append(" ".repeat(99)).append('\n') }
        sb.append("<?xpacket end=\"w\"?>")
        return sb.toString()
    }

    /** The IPTC-IIM datasets for [info], in UTF-8; null when there is nothing to write. */
    fun iim(info: IptcInfo): ByteArray? {
        if (info.isEmpty) return null
        val out = ByteArrayOutputStream()
        fun dataset(record: Int, tag: Int, value: ByteArray) {
            out.write(0x1C)
            out.write(record)
            out.write(tag)
            out.write(value.size shr 8)
            out.write(value.size and 0xFF)
            out.write(value)
        }
        fun text(tag: Int, value: String, max: Int) {
            if (value.isNotBlank()) dataset(2, tag, utf8(value, max))
        }
        // Coded character set: ESC % G, UTF-8.
        dataset(1, 90, byteArrayOf(0x1B, 0x25, 0x47))
        dataset(2, 0, byteArrayOf(0, 4))
        text(5, info.title, 64)
        text(105, info.title, 256)
        for (k in info.keywords) text(25, k, 64)
        text(80, info.creator, 32)
        text(116, info.copyright, 128)
        text(120, info.caption, 2000)
        return out.toByteArray()
    }

    /** A Photoshop image resource block (8BIM 0x0404) holding [iim]: the body of JPEG APP13 or TIFF tag 34377. */
    fun photoshopResources(iim: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("8BIM".toByteArray(Charsets.ISO_8859_1))
        out.write(0x04); out.write(0x04)
        // Empty Pascal name, padded to an even length.
        out.write(0); out.write(0)
        out.write(be32(iim.size))
        out.write(iim)
        if (iim.size % 2 != 0) out.write(0)
        return out.toByteArray()
    }

    /**
     * [jpeg] with XMP and IPTC-IIM segments for [info] after its leading APP segments.
     *
     * An Ultra HDR file already has an XMP packet that announces its gain map: ours goes into
     * that packet as a second description instead of replacing it. The new segments also go in
     * before the MPF segment, whose offset to the gain map counts from that segment onwards, so
     * the gain map is still found.
     */
    fun intoJpeg(jpeg: ByteArray, info: IptcInfo, marks: XmpRating? = null, aiSource: String? = null): ByteArray {
        val ours = xmp(info, marks, aiSource)
        val iim = iim(info)
        if (ours == null && iim == null) return jpeg
        require(jpeg.size >= 4 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) { "Not a JPEG" }
        // The leading APP0..APP15 segments (JFIF, EXIF, ICC, MPF) as (start, end).
        val kept = ArrayList<IntArray>()
        var old: String? = null
        var mpf = -1
        var i = 2
        while (i + 4 <= jpeg.size && jpeg[i] == 0xFF.toByte()) {
            val marker = jpeg[i + 1].toInt() and 0xFF
            if (marker !in 0xE0..0xEF) break
            val length = ((jpeg[i + 2].toInt() and 0xFF) shl 8) or (jpeg[i + 3].toInt() and 0xFF)
            val end = i + 2 + length
            if (end > jpeg.size) break
            val isXmp = marker == 0xE1 && startsWith(jpeg, i + 4, XMP_JPEG_HEADER)
            when {
                isXmp -> if (old == null) {
                    val at = i + 4 + XMP_JPEG_HEADER.length
                    old = String(jpeg, at, end - at, Charsets.UTF_8)
                }
                marker == 0xED && startsWith(jpeg, i + 4, PHOTOSHOP_HEADER) -> Unit
                else -> {
                    if (marker == 0xE2 && mpf < 0 && startsWith(jpeg, i + 4, MPF_HEADER)) mpf = kept.size
                    kept += intArrayOf(i, end)
                }
            }
            i = end
        }
        // An old packet is kept only when it describes a gain map; other ones are replaced.
        val gainMap = old?.takeIf { it.contains(GAIN_MAP_NAMESPACE) }
        val packet = when {
            gainMap == null -> ours
            ours == null -> gainMap
            else -> merged(gainMap, ours) ?: gainMap
        }
        val xmp = packet?.toByteArray(Charsets.UTF_8)?.takeIf { it.size <= MAX_JPEG_XMP }
        val out = ByteArrayOutputStream(jpeg.size + 4096)
        out.write(jpeg, 0, 2)
        val insertAt = if (mpf >= 0) mpf else kept.size
        for ((k, seg) in kept.withIndex()) {
            if (k == insertAt) writeNew(out, xmp, iim)
            out.write(jpeg, seg[0], seg[1] - seg[0])
        }
        if (insertAt == kept.size) writeNew(out, xmp, iim)
        out.write(jpeg, i, jpeg.size - i)
        return out.toByteArray()
    }

    private fun writeNew(out: ByteArrayOutputStream, xmp: ByteArray?, iim: ByteArray?) {
        if (xmp != null) segment(out, 0xE1, XMP_JPEG_HEADER.toByteArray(Charsets.ISO_8859_1) + xmp)
        if (iim != null) {
            val body = PHOTOSHOP_HEADER.toByteArray(Charsets.ISO_8859_1) + photoshopResources(iim)
            if (body.size + 2 <= 0xFFFF) segment(out, 0xED, body)
        }
    }

    /** [into] with the rdf:Description of [from] added next to its own; null if either has none. */
    internal fun merged(into: String, from: String): String? {
        val start = from.indexOf("<rdf:Description")
        val end = from.indexOf("</rdf:Description>")
        val close = into.lastIndexOf("</rdf:RDF>")
        if (start < 0 || end < start || close < 0) return null
        val description = from.substring(start, end + "</rdf:Description>".length)
        return into.substring(0, close) + description + "\n " + into.substring(close)
    }

    /** [png] with an iTXt chunk holding the XMP packet for [info], before its image data. */
    fun intoPng(png: ByteArray, info: IptcInfo, marks: XmpRating? = null, aiSource: String? = null): ByteArray {
        val xmp = xmp(info, marks, aiSource) ?: return png
        val data = ByteArrayOutputStream().apply {
            write("XML:com.adobe.xmp".toByteArray(Charsets.ISO_8859_1))
            // Null separator, uncompressed, compression method, empty language and translated keyword.
            write(byteArrayOf(0, 0, 0, 0, 0))
            write(xmp.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        var i = 8
        while (i + 8 <= png.size) {
            val length = be32(png, i)
            val type = String(png, i + 4, 4, Charsets.ISO_8859_1)
            if (type == "IDAT" || type == "IEND") {
                val out = ByteArrayOutputStream(png.size + data.size + 12)
                out.write(png, 0, i)
                out.write(be32(data.size))
                val typeAndData = "iTXt".toByteArray(Charsets.ISO_8859_1) + data
                out.write(typeAndData)
                out.write(be32(CRC32().apply { update(typeAndData) }.value.toInt()))
                out.write(png, i, png.size - i)
                return out.toByteArray()
            }
            i += 12 + length
        }
        return png
    }

    /**
     * [webp] with an "XMP " chunk for [info]. Only the extended (VP8X) layout can carry metadata:
     * ExifInterface writes it when it stores EXIF, and a plain file is turned into one here.
     */
    fun intoWebp(webpFile: ByteArray, info: IptcInfo, marks: XmpRating? = null, aiSource: String? = null): ByteArray {
        val xmp = xmp(info, marks, aiSource)?.toByteArray(Charsets.UTF_8) ?: return webpFile
        val webp = extendedWebp(webpFile)
        if (webp.size < 30 || String(webp, 0, 4, Charsets.ISO_8859_1) != "RIFF" ||
            String(webp, 8, 4, Charsets.ISO_8859_1) != "WEBP" || String(webp, 12, 4, Charsets.ISO_8859_1) != "VP8X"
        ) {
            return webp
        }
        val out = ByteArrayOutputStream(webp.size + xmp.size + 16)
        // Copy every chunk but an old XMP one.
        out.write(webp, 0, 12)
        var i = 12
        while (i + 8 <= webp.size) {
            val type = String(webp, i, 4, Charsets.ISO_8859_1)
            val size = le32(webp, i + 4)
            val end = minOf(webp.size, i + 8 + size + (size and 1))
            if (type != "XMP ") out.write(webp, i, end - i)
            i = end
        }
        out.write("XMP ".toByteArray(Charsets.ISO_8859_1))
        out.write(le32(xmp.size))
        out.write(xmp)
        if (xmp.size % 2 != 0) out.write(0)
        val bytes = out.toByteArray()
        // VP8X flags: bit 2 says an XMP chunk follows the image.
        bytes[20] = (bytes[20].toInt() or 0x04).toByte()
        val riff = le32(bytes.size - 8)
        System.arraycopy(riff, 0, bytes, 4, 4)
        return bytes
    }

    /**
     * [webp] with a VP8X header before its image, as the extended layout wants, if it is a plain
     * lossy (VP8) or lossless (VP8L) file; otherwise as it is.
     */
    internal fun extendedWebp(webp: ByteArray): ByteArray {
        if (webp.size < 30 || !startsWith(webp, 0, "RIFF") || !startsWith(webp, 8, "WEBP")) return webp
        fun u(at: Int) = webp[at].toInt() and 0xFF
        val width: Int
        val height: Int
        var flags = 0
        when {
            // A frame tag of three bytes, the start code, then two 14-bit sizes.
            startsWith(webp, 12, "VP8 ") && u(23) == 0x9D && u(24) == 0x01 && u(25) == 0x2A -> {
                width = (u(26) or (u(27) shl 8)) and 0x3FFF
                height = (u(28) or (u(29) shl 8)) and 0x3FFF
            }
            // A signature byte, then two 14-bit sizes less one and the alpha bit.
            startsWith(webp, 12, "VP8L") && u(20) == 0x2F -> {
                val bits = le32(webp, 21)
                width = (bits and 0x3FFF) + 1
                height = ((bits ushr 14) and 0x3FFF) + 1
                if ((bits ushr 28) and 1 == 1) flags = 0x10
            }
            else -> return webp
        }
        if (width == 0 || height == 0) return webp
        val header = "VP8X".toByteArray(Charsets.ISO_8859_1) + le32(10) + le32(flags) +
            le32(width - 1).copyOf(3) + le32(height - 1).copyOf(3)
        val out = webp.copyOfRange(0, 12) + header + webp.copyOfRange(12, webp.size)
        le32(out.size - 8).copyInto(out, 4)
        return out
    }

    /** [value] as UTF-8, cut to at most [max] bytes without splitting a character. */
    internal fun utf8(value: String, max: Int): ByteArray {
        val bytes = value.trim().toByteArray(Charsets.UTF_8)
        if (bytes.size <= max) return bytes
        var end = max
        // Step back over continuation bytes (10xxxxxx) to a character boundary.
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return bytes.copyOf(end)
    }

    private fun segment(out: ByteArrayOutputStream, marker: Int, body: ByteArray) {
        val length = body.size + 2
        out.write(0xFF)
        out.write(marker)
        out.write(length shr 8)
        out.write(length and 0xFF)
        out.write(body)
    }

    private fun escape(s: String): String = buildString {
        for (c in s.trim()) {
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                else -> if (c < ' ' && c != '\n' && c != '\t') append(' ') else append(c)
            }
        }
    }

    private fun startsWith(b: ByteArray, at: Int, prefix: String): Boolean =
        at + prefix.length <= b.size && String(b, at, prefix.length, Charsets.ISO_8859_1) == prefix

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun be32(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
        ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)
    private fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or
        ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
}
