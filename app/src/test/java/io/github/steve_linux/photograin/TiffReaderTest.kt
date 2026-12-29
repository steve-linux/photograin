// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.TiffReader
import io.github.steve_linux.photograin.data.TiffWriter
import io.github.steve_linux.photograin.model.ColorProfile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TiffReaderTest {
    private fun sample16(x: Int, y: Int, c: Int) = (x * 997 + y * 6151 + c * 20011) % 65536
    private fun sample8(x: Int, y: Int, c: Int) = (x * 29 + y * 53 + c * 101) % 256
    private fun to8(v: Int) = (v * 255 + 32767) / 65535

    private fun rgb(p: Int) = intArrayOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF)

    /** Every row of [file] (or a region of it), as ARGB. */
    private fun decode(file: File, rect: IntArray? = null, sample: Int = 1, check: (TiffReader) -> Unit = {}): List<IntArray> =
        RandomAccessFile(file, "r").use { raf ->
            val reader = TiffReader.open(raf.channel)
            check(reader)
            val r = rect ?: intArrayOf(0, 0, reader.width, reader.height)
            val rows = ArrayList<IntArray>()
            reader.decode(r[0], r[1], r[2], r[3], sample) { y, row ->
                assertEquals(rows.size, y)
                rows += row.copyOf()
            }
            rows
        }

    private fun written(w: Int, h: Int, icc: ByteArray? = null, value: (Int, Int, Int) -> Int = ::sample16): File {
        val file = File.createTempFile("tiff", ".tif")
        TiffWriter.write(file, w, h, icc, null, "Photograin") { y, s ->
            for (x in 0 until w) for (c in 0 until 3) s[x * 3 + c] = value(x, y, c).toShort()
        }
        return file
    }

    private fun fixture(name: String): File =
        File.createTempFile(name, ".tif").apply { writeBytes(Base64.getDecoder().decode(FIXTURES.getValue(name))) }

    /** [file] with all its strips joined in one Deflate strip, as some programs write a photo. */
    private fun oneStrip(w: Int, h: Int): File {
        val row = ByteArray(w * 6)
        val packed = ByteArrayOutputStream()
        DeflaterOutputStream(packed).use { out ->
            for (y in 0 until h) {
                for (x in 0 until w) for (c in 0 until 3) {
                    val v = sample16(x, y, c)
                    row[(x * 3 + c) * 2] = v.toByte()
                    row[(x * 3 + c) * 2 + 1] = (v shr 8).toByte()
                }
                out.write(row)
            }
        }
        val data = packed.toByteArray()
        val tags = listOf(
            listOf(256, 4, 1, w), listOf(257, 4, 1, h), listOf(258, 3, 1, 16), listOf(259, 3, 1, 8), listOf(262, 3, 1, 2),
            listOf(273, 4, 1, 8), listOf(277, 3, 1, 3), listOf(278, 4, 1, h), listOf(279, 4, 1, data.size),
        )
        val out = ByteBuffer.allocate(8 + data.size + 2 + tags.size * 12 + 4).order(ByteOrder.LITTLE_ENDIAN)
        out.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8 + data.size).put(data).putShort(tags.size.toShort())
        for ((tag, type, count, value) in tags) out.putShort(tag.toShort()).putShort(type.toShort()).putInt(count).putInt(value)
        return File.createTempFile("strip", ".tif").apply { writeBytes(out.array()) }
    }

    @Test
    fun aTallCompressedStripIsReadInPartsLikeAWhole() {
        val w = 700
        val h = 1100 // more than the 4 MB from which the strip is unpacked to a file
        val file = oneStrip(w, h)
        val scratch = Files.createTempDirectory("scratch").toFile()
        try {
            RandomAccessFile(file, "r").use { raf ->
                TiffReader.open(raf.channel, scratch).use { reader ->
                    // As an export reads it: tile by tile, then rows above again.
                    for (top in intArrayOf(0, 256, 512, 1000, 100)) for (left in intArrayOf(0, 350)) {
                        val bottom = minOf(h, top + 256)
                        var rows = 0
                        reader.decode(left, top, left + 350, bottom, 1) { y, row ->
                            rows++
                            for (x in intArrayOf(0, 177, 349)) {
                                for (c in 0 until 3) assertEquals(to8(sample16(left + x, top + y, c)), rgb(row[x])[c])
                            }
                        }
                        assertEquals(bottom - top, rows)
                    }
                }
            }
            assertEquals(0, scratch.list()!!.size)
        } finally {
            file.delete()
            scratch.delete()
        }
    }

    @Test
    fun readsWhatTiffWriterWrites() {
        val w = 300
        val h = 500 // several strips
        val file = written(w, h)
        try {
            val rows = decode(file) { reader ->
                assertEquals(w, reader.width)
                assertEquals(h, reader.height)
                assertEquals(1, reader.orientation)
                assertEquals(ColorProfile.SRGB, reader.profile)
            }
            assertEquals(h, rows.size)
            for (y in 0 until h) for (x in 0 until w) {
                val p = rgb(rows[y][x])
                for (c in 0 until 3) assertEquals("($x, $y, $c)", to8(sample16(x, y, c)), p[c])
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun decodesARegion() {
        val file = written(300, 500)
        try {
            val rows = decode(file, intArrayOf(17, 211, 141, 250))
            assertEquals(39, rows.size)
            assertEquals(124, rows[0].size)
            for (y in rows.indices) for (x in 0 until 124) {
                assertEquals(to8(sample16(17 + x, 211 + y, 1)), rgb(rows[y][x])[1])
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun averagesWhenSampled() {
        // Each 4x4 block is flat, so its average is exact; the last block is cut to 3 x 2.
        val value = { x: Int, y: Int, c: Int -> ((x / 4) * 4000 + (y / 4) * 9000 + c * 1000) % 65536 }
        val file = written(23, 14, value = value)
        try {
            val rows = decode(file, sample = 4)
            assertEquals(4, rows.size)
            assertEquals(6, rows[0].size)
            for (y in 0 until 4) for (x in 0 until 6) {
                assertEquals(to8(value(x * 4, y * 4, 2)), rgb(rows[y][x])[2])
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun readsLzwBigEndianStrips() = checkFixture("lzwBigEndian", 13, 9) { x, y -> intArrayOf(sample8(x, y, 0), sample8(x, y, 1), sample8(x, y, 2)) }

    @Test
    fun readsDeflateTiles() = checkFixture("deflateTiles16", 37, 21) { x, y -> IntArray(3) { to8(sample16(x, y, it)) } }

    @Test
    fun readsPackBitsGray() = checkFixture("packBitsGray", 13, 9) { x, y -> sample8(x, y, 0).let { intArrayOf(it, it, it) } }

    @Test
    fun readsPalette() = checkFixture("palette", 13, 9) { x, y -> sample8(x, y, 0).let { intArrayOf(it, 255 - it, 128) } }

    @Test
    fun ignoresAlpha() = checkFixture("rgba", 13, 9) { x, y -> IntArray(3) { sample8(x, y, it) } }

    @Test
    fun regionOfTiles() {
        val file = fixture("deflateTiles16")
        try {
            val rows = decode(file, intArrayOf(14, 5, 35, 20))
            for (y in rows.indices) for (x in 0 until 21) {
                assertEquals(IntArray(3) { to8(sample16(14 + x, 5 + y, it)) }.toList(), rgb(rows[y][x]).toList())
            }
        } finally {
            file.delete()
        }
    }

    private fun checkFixture(name: String, w: Int, h: Int, expected: (Int, Int) -> IntArray) {
        val file = fixture(name)
        try {
            val rows = decode(file) { assertEquals(w, it.width); assertEquals(h, it.height) }
            for (y in 0 until h) for (x in 0 until w) assertEquals("$name ($x, $y)", expected(x, y).toList(), rgb(rows[y][x]).toList())
        } finally {
            file.delete()
        }
    }

    @Test
    fun srgbProfileStaysSrgb() {
        val file = written(20, 10, icc(SRGB_COLORANTS, srgbCurve()))
        try {
            val rows = decode(file) { assertEquals(ColorProfile.SRGB, it.profile) }
            assertEquals(to8(sample16(7, 3, 0)), rgb(rows[3][7])[0])
        } finally {
            file.delete()
        }
    }

    @Test
    fun displayP3StaysTheSame() {
        val file = written(20, 10, icc(P3_COLORANTS, srgbCurve()))
        try {
            val rows = decode(file) { assertEquals(ColorProfile.DISPLAY_P3, it.profile) }
            for (y in 0 until 10) for (x in 0 until 20) {
                val p = rgb(rows[y][x])
                for (c in 0 until 3) assertTrue("($x, $y, $c) ${p[c]}", kotlin.math.abs(p[c] - to8(sample16(x, y, c))) <= 2)
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun adobeRgbBecomesP3() {
        // Mid gray stays neutral; pure Adobe RGB green lies outside P3 and lands near its green.
        val gamma = curv(563.0 / 256)
        val file = written(2, 1, icc(ADOBE_COLORANTS, gamma)) { x, _, c -> if (x == 0) 32768 else if (c == 1) 65535 else 0 }
        try {
            val rows = decode(file) { assertEquals(ColorProfile.DISPLAY_P3, it.profile) }
            val gray = rgb(rows[0][0])
            // 0.5 ^ 2.2 = 0.218 of white, 129 on the sRGB curve.
            for (c in 0 until 3) assertTrue("gray ${gray.toList()}", kotlin.math.abs(gray[c] - 129) <= 2)
            val green = rgb(rows[0][1])
            assertTrue("green ${green.toList()}", green[1] >= 240 && green[0] <= 10 && green[2] <= 60)
        } finally {
            file.delete()
        }
    }

    @Test
    fun lzwDecodesKwKwK() {
        // "abababab": codes a, b, ab (258), aba (260, the code being defined), b, then the end.
        val codes = intArrayOf(256, 'a'.code, 'b'.code, 258, 260, 'b'.code, 257)
        val bits = StringBuilder()
        for (c in codes) bits.append(c.toString(2).padStart(9, '0'))
        while (bits.length % 8 != 0) bits.append('0')
        val bytes = ByteArray(bits.length / 8) { bits.substring(it * 8, it * 8 + 8).toInt(2).toByte() }
        assertEquals("abababab", String(TiffReader.lzw(bytes, 100)))
    }

    @Test
    fun packBitsRuns() {
        val data = byteArrayOf(2, 1, 2, 3, -3, 9, -128, 0, 7)
        assertEquals(listOf<Byte>(1, 2, 3, 9, 9, 9, 9, 7), TiffReader.packBits(data, 100).toList())
    }

    @Test(expected = TiffReader.UnsupportedTiff::class)
    fun refusesOtherFiles() {
        val file = File.createTempFile("not", ".tif").apply { writeBytes(ByteArray(64) { 0xFF.toByte() }) }
        try {
            decode(file)
        } finally {
            file.delete()
        }
    }

    // A matrix/TRC ICC profile with [colorants] (red, green, blue XYZ, D50) and one curve for all three.
    private fun icc(colorants: DoubleArray, curve: ByteArray): ByteArray {
        val tags = listOf("rXYZ", "gXYZ", "bXYZ")
        val body = ByteArrayOutputStream()
        val table = ByteArrayOutputStream()
        val start = 128 + 4 + 6 * 12
        fun be32(v: Long) = ByteBuffer.allocate(4).putInt(v.toInt()).array()
        fun s15(v: Double) = be32(Math.round(v * 65536))
        tags.forEachIndexed { i, sig ->
            table.write(sig.toByteArray()); table.write(be32((start + body.size()).toLong())); table.write(be32(20))
            body.write("XYZ ".toByteArray()); body.write(ByteArray(4))
            for (k in 0 until 3) body.write(s15(colorants[i * 3 + k]))
        }
        val curveAt = start + body.size()
        body.write(curve)
        for (sig in listOf("rTRC", "gTRC", "bTRC")) {
            table.write(sig.toByteArray()); table.write(be32(curveAt.toLong())); table.write(be32(curve.size.toLong()))
        }
        val header = ByteArray(128)
        "RGB ".toByteArray().copyInto(header, 16)
        "acsp".toByteArray().copyInto(header, 36)
        val out = ByteArrayOutputStream()
        out.write(header); out.write(be32(6)); out.write(table.toByteArray()); out.write(body.toByteArray())
        val bytes = out.toByteArray()
        be32(bytes.size.toLong()).copyInto(bytes, 0)
        return bytes
    }

    private fun srgbCurve(): ByteArray {
        val b = ByteBuffer.allocate(12 + 5 * 4)
        b.put("para".toByteArray()).putInt(0).putShort(3).putShort(0)
        for (v in doubleArrayOf(2.4, 1 / 1.055, 0.055 / 1.055, 1 / 12.92, 0.04045)) b.putInt(Math.round(v * 65536).toInt())
        return b.array()
    }

    private fun curv(gamma: Double): ByteArray =
        ByteBuffer.allocate(14).put("curv".toByteArray()).putInt(0).putInt(1).putShort(Math.round(gamma * 256).toInt().toShort()).array()

    private companion object {
        val SRGB_COLORANTS = doubleArrayOf(0.4361, 0.2225, 0.0139, 0.3851, 0.7169, 0.0971, 0.1431, 0.0606, 0.7141)
        val P3_COLORANTS = doubleArrayOf(0.5151, 0.2412, -0.0011, 0.2920, 0.6922, 0.0419, 0.1571, 0.0666, 0.7841)
        val ADOBE_COLORANTS = doubleArrayOf(0.6097, 0.3111, 0.0195, 0.2053, 0.6257, 0.0609, 0.1492, 0.0632, 0.7446)

        /** Small TIFFs written by libtiff-compatible tifffile 2026.12.12; see each test for the pattern. */
        val FIXTURES = mapOf(
            "lzwBigEndian" to (
                "TU0AKgAAAAgAEAEAAAQAAAABAAAADQEBAAQAAAABAAAACQECAAMAAAADAAAAzgEDAAMAAAABAAUAAAEGAAMAAAABAAIAAAEOAAIA" +
                "AAAWAAAA1AERAAQAAAADAAAA+gEVAAMAAAABAAMAAAEWAAQAAAABAAAABAEXAAMAAAADAAABBgEaAAUAAAABAAABDAEbAAUAAAAB" +
                "AAABFAEcAAMAAAABAAEAAAEoAAMAAAABAAEAAAExAAIAAAAMAAABHAE9AAMAAAABAAIAAAAAAAAACAAIAAh7InNoYXBlIjogWzks" +
                "IDEzLCAzXX0AAAAAAAAAAAAAAAAAAAAAAAAAATAAAAFVAAABegAlACUADwAAAAEAAAABAAAAAQAAAAF0aWZmZmlsZS5weQAAAAAA" +
                "AAAAAIAADKyg7BYNB4RCYVCxqmn/C4hEYgameNIlF4wnwIaYxHYhAQCANQcp4OwWDQeEQmFQsEm5pwuIRGID5RgiJReMHNsD2MR2" +
                "IQEAgCoBpyDsFg0HhEJhULgI"),
            "deflateTiles16" to (
                "SUkqAAgAAAARAAABBAABAAAAJQAAAAEBBAABAAAAFQAAAAIBAwADAAAA2gAAAAMBAwABAAAACAAAAAYBAwABAAAAAgAAAA4BAgAX" +
                "AAAA4AAAABUBAwABAAAAAwAAABoBBQABAAAABgEAABsBBQABAAAADgEAABwBAwABAAAAAQAAACgBAwABAAAAAQAAADEBAgAMAAAA" +
                "FgEAAD0BAwABAAAAAgAAAEIBBAABAAAAEAAAAEMBBAABAAAAEAAAAEQBBAAGAAAAIgEAAEUBAwAGAAAAOgEAAAAAAAAQABAAEAB7" +
                "InNoYXBlIjogWzIxLCAzNywgM119AAAAAAAAAAAAAAAAAAAAAAEAAAABAAAAAQAAAAEAAAB0aWZmZmlsZS5weQBQAQAA/wEAALEC" +
                "AADYAwAAHgQAAGQEAACvALIAJwFGAEYAaAAAAAAAAAAAAAAAeJxjYND2C5vzlJlWkF3CKC12C+Xm4IJ8BpZ1KWcoNwcXFPVwmJb9" +
                "hHJzcEGZBPd1RX8oNwcXVK7wO1YpQrk5uKDWhNB7DTqUm4MLGq6I+dbuQrk5uKDFgWS+vhjKzcEF7W9kqU0todwcXNDtQ6HdnB7K" +
                "zcEFfTkqwhYvodwcXDBEoT5v1R7KzcEFoy3a2jZeodwcXDApoHfejjeUm4MLZmZM2bafhXJzcEEAF9e153icC7Cr7ll26ykzrWB4" +
                "WNOStZ8oNwcXjMvr3LOFi3JzcMHUtglXditRbg4umDNv+ptDVpSbgwsWb5vHcjKIcnNwwapzS2UuZFFuDi7Y+GyNyfUmys3BBTv+" +
                "bfa5N4tyc3DBfrFdKU83UW4OLjhN72DNm1OUm4MLznU7MeXzI8rNwQWXxJ1f8+sX5ebggqvLrh1hFKbcHFxwU9/dOxzalJuDC+5c" +
                "9uQLvzPl5uCCAAoWw4p4nFtQc/rUN4mnzNjhmeKFqmXXGSgAy6dcevTXAJf5R6Nn8ebvZ6AArFtz8xeLJy7z9zlP/pqxnIECsPXI" +
                "AyHuRFzmb9fuuZvYz0AB2HPnuZZQJS7zNwi3Ho0qZ6AAHP7yzklyIi7zV/6uWxscz0ABOMXzNUphJS7zFz0un+rjzkABuKjyp0j9" +
                "IC7zZ58uqHXVZ6AA3LBh7ta7icv8KZszU+3EGSgA90O4Fpt+xGV+7+wkX/P/DBSAZzmCu204cZnf1hxtavCcgQLwtkXisrMiLvPr" +
                "s0NkNc8zUAC+zJF/7WWJy/yKYF9Wpe0MFIDfW9SYAwNxmV9o7fZWej4DBYDprK50RCYu87OU7a+KtDNQADifmhjHN+IyP5nbYi9v" +
                "PgMFAADYmQo4eJwraJh97pjMU2ZawfIZi56dNaHcHFywbsPKf1d8KDcHF2w9sUHsdgrl5uCCPQ+26z2qodwcXJBhFIyCUTAKcAAA" +
                "63LdsnicO7DvNY9Y9FNmWsHj1z6pyBZTbg4ueO7dTxuVbsrNwQWvsjGEai+m3Bxc8I4ce67RbsrNwQUZRsEoGAWjAAcAAOsf2gt4" +
                "nBP4a+2dNvMpM3YY89lwKVs4AwVAXNQpOXcjLvNDb2v1/rdjoADI6XpWl5zEZb7fYeXSH2oMFABV14DJ1Q9xme++Wib2Ix8DBUAn" +
                "Nnx1009c5jtMFnV99Y1hFIyCUTAKaAAAxJ9QwQ=="),
            "packBitsGray" to (
                "SUkqAAgAAAAOAAABBAABAAAADQAAAAEBBAABAAAACQAAAAIBAwABAAAACAAAAAMBAwABAAAABYAAAAYBAwABAAAAAQAAAA4BAgAT" +
                "AAAAtgAAABEBBAADAAAA2AAAABUBAwABAAAAAQAAABYBBAABAAAAAwAAABcBAwADAAAA5AAAABoBBQABAAAA6gAAABsBBQABAAAA" +
                "8gAAACgBAwABAAAAAQAAADEBAgAMAAAA+gAAAAAAAAB7InNoYXBlIjogWzksIDEzXX0AAAAAAAAAAAAAAAAAAAAAEAEAADoBAABk" +
                "AQAAKgAqACoAAQAAAAEAAAABAAAAAQAAAHRpZmZmaWxlLnB5AAAAAAAAAAAAAAAMAB06V3SRrsvoBSI/XAw1Um+MqcbjAB06V3SR" +
                "DGqHpMHe+xg1Um+MqcYMn7zZ9hMwTWqHpMHe+wzU8Q4rSGWCn7zZ9hMwDAkmQ2B9mrfU8Q4rSGUMPlt4lbLP7AkmQ2B9mgxzkK3K" +
                "5wQhPlt4lbLPDKjF4v8cOVZzkK3K5wQ="),
            "palette" to (
                "SUkqAAgAAAAPAAABBAABAAAADQAAAAEBBAABAAAACQAAAAIBAwABAAAACAAAAAMBAwABAAAAAQAAAAYBAwABAAAAAwAAAA4BAgAT" +
                "AAAAwgAAABEBBAABAAAAAAcAABUBAwABAAAAAQAAABYBBAABAAAACQAAABcBBAABAAAAdQAAABoBBQABAAAA5AAAABsBBQABAAAA" +
                "7AAAACgBAwABAAAAAQAAADEBAgAMAAAA9AAAAEABAwAAAwAAAAEAAAAAAAB7InNoYXBlIjogWzksIDEzXX0AAAAAAAAAAAAAAAAA" +
                "AAAAAQAAAAEAAAABAAAAAQAAAHRpZmZmaWxlLnB5AAAAAQECAgMDBAQFBQYGBwcICAkJCgoLCwwMDQ0ODg8PEBARERISExMUFBUV" +
                "FhYXFxgYGRkaGhsbHBwdHR4eHx8gICEhIiIjIyQkJSUmJicnKCgpKSoqKyssLC0tLi4vLzAwMTEyMjMzNDQ1NTY2Nzc4ODk5Ojo7" +
                "Ozw8PT0+Pj8/QEBBQUJCQ0NEREVFRkZHR0hISUlKSktLTExNTU5OT09QUFFRUlJTU1RUVVVWVldXWFhZWVpaW1tcXF1dXl5fX2Bg" +
                "YWFiYmNjZGRlZWZmZ2doaGlpampra2xsbW1ubm9vcHBxcXJyc3N0dHV1dnZ3d3h4eXl6ent7fHx9fX5+f3+AgIGBgoKDg4SEhYWG" +
                "hoeHiIiJiYqKi4uMjI2Njo6Pj5CQkZGSkpOTlJSVlZaWl5eYmJmZmpqbm5ycnZ2enp+foKChoaKio6OkpKWlpqanp6ioqamqqqur" +
                "rKytra6ur6+wsLGxsrKzs7S0tbW2tre3uLi5ubq6u7u8vL29vr6/v8DAwcHCwsPDxMTFxcbGx8fIyMnJysrLy8zMzc3Ozs/P0NDR" +
                "0dLS09PU1NXV1tbX19jY2dna2tvb3Nzd3d7e39/g4OHh4uLj4+Tk5eXm5ufn6Ojp6erq6+vs7O3t7u7v7/Dw8fHy8vPz9PT19fb2" +
                "9/f4+Pn5+vr7+/z8/f3+/v/////+/v39/Pz7+/r6+fn4+Pf39vb19fT08/Py8vHx8PDv7+7u7e3s7Ovr6urp6ejo5+fm5uXl5OTj" +
                "4+Li4eHg4N/f3t7d3dzc29va2tnZ2NjX19bW1dXU1NPT0tLR0dDQz8/Ozs3NzMzLy8rKycnIyMfHxsbFxcTEw8PCwsHBwMC/v76+" +
                "vb28vLu7urq5ubi4t7e2trW1tLSzs7KysbGwsK+vrq6traysq6uqqqmpqKinp6ampaWkpKOjoqKhoaCgn5+enp2dnJybm5qamZmY" +
                "mJeXlpaVlZSUk5OSkpGRkJCPj46OjY2MjIuLioqJiYiIh4eGhoWFhISDg4KCgYGAgH9/fn59fXx8e3t6enl5eHh3d3Z2dXV0dHNz" +
                "cnJxcXBwb29ubm1tbGxra2pqaWloaGdnZmZlZWRkY2NiYmFhYGBfX15eXV1cXFtbWlpZWVhYV1dWVlVVVFRTU1JSUVFQUE9PTk5N" +
                "TUxMS0tKSklJSEhHR0ZGRUVERENDQkJBQUBAPz8+Pj09PDw7Ozo6OTk4ODc3NjY1NTQ0MzMyMjExMDAvLy4uLS0sLCsrKiopKSgo" +
                "JycmJiUlJCQjIyIiISEgIB8fHh4dHRwcGxsaGhkZGBgXFxYWFRUUFBMTEhIRERAQDw8ODg0NDAwLCwoKCQkICAcHBgYFBQQEAwMC" +
                "AgEBAACAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICA" +
                "gICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgICAgAAdOld0ka7L" +
                "6AUiP1w1Um+MqcbjAB06V3SRaoekwd77GDVSb4ypxp+82fYTME1qh6TB3vvU8Q4rSGWCn7zZ9hMwCSZDYH2at9TxDitIZT5beJWy" +
                "z+wJJkNgfZpzkK3K5wQhPlt4lbLPqMXi/xw5VnOQrcrnBA=="),
            "rgba" to (
                "SUkqAAgAAAAQAAABBAABAAAADQAAAAEBBAABAAAACQAAAAIBAwAEAAAAzgAAAAMBAwABAAAAAQAAAAYBAwABAAAAAgAAAA4BAgAW" +
                "AAAA1gAAABEBBAABAAAAIAEAABUBAwABAAAABAAAABYBBAABAAAACQAAABcBBAABAAAA1AEAABoBBQABAAAA/AAAABsBBQABAAAA" +
                "BAEAABwBAwABAAAAAQAAACgBAwABAAAAAQAAADEBAgAMAAAADAEAAFIBAwABAAAAAgAAAAAAAAAIAAgACAAIAHsic2hhcGUiOiBb" +
                "OSwgMTMsIDRdfQAAAAAAAAAAAAAAAAAAAAAAAQAAAAEAAAABAAAAAQAAAHRpZmZmaWxlLnB5AAAAAAAAAAAAAGXKLx2C50w6nwRp" +
                "V7whhnTZPqOR9lvArhN43cswlfroTbIXBWrPNCKH7FE/pAluXMEmizWa/2RStxyBb9Q5nozxVrupDnPYxiuQ9eNIrRIAZcovHYLn" +
                "TDqfBGlXvCGGdNk+o5H2W8BqzzSZh+xRtqQJbtPBJovw3kOoDftgxSoYfeJHNZr/ZFK3HIFv1DmejPFWu6kOc9jGK5D1nwRpzrwh" +
                "huvZPqMI9lvAJRN43UIwlfpfTbIXfGrPNJmH7FG2pAlu08Emi/DeQ6gN+2DFKtQ5ngPxVrsgDnPYPSuQ9VpIrRJ3ZcovlILnTLGf" +
                "BGnOvCGG69k+owj2W8AlE3jdQjCV+l8JbtM4JovwVUOoDXJgxSqPfeJHrJr/ZMm3HIHm1DmeA/FWuyAOc9g9K5D1WkitEndlyi+U" +
                "PqMIbVvAJYp43UKnlfpfxLIXfOHPNJn+7FG2Gwlu0zgmi/BVQ6gNcmDFKo994kesmv9kyXPYPaKQ9Vq/rRJ33MovlPnnTLEWBGnO" +
                "MyGG61A+owhtW8AlinjdQqeV+l/Eshd84c80mf6oDXLXxSqP9OJHrBH/ZMkuHIHmSzmeA2hWuyCFc9g9opD1Wr+tEnfcyi+U+edM" +
                "sRYEac4z"),
        )
    }
}
