// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.DcpProfile
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DcpProfileTest {
    /** One IFD entry: tag, TIFF type and its value bytes (little endian). */
    private class Tag(val tag: Int, val type: Int, val count: Int, val value: ByteArray)

    private fun ascii(tag: Int, s: String) = (s + "\u0000").toByteArray(Charsets.ISO_8859_1).let { Tag(tag, 2, it.size, it) }
    private fun longs(tag: Int, vararg v: Int) =
        Tag(tag, 4, v.size, ByteBuffer.allocate(4 * v.size).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putInt(it) } }.array())
    private fun shorts(tag: Int, vararg v: Int) =
        Tag(tag, 3, v.size, ByteBuffer.allocate(2 * v.size).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putShort(it.toShort()) } }.array())
    private fun floats(tag: Int, v: FloatArray) =
        Tag(tag, 11, v.size, ByteBuffer.allocate(4 * v.size).order(ByteOrder.LITTLE_ENDIAN).apply { v.forEach { putFloat(it) } }.array())

    private fun srationals(tag: Int, v: DoubleArray) = Tag(
        tag, 10, v.size,
        ByteBuffer.allocate(8 * v.size).order(ByteOrder.LITTLE_ENDIAN).apply {
            v.forEach { putInt(Math.round(it * 10000).toInt()); putInt(10000) }
        }.array(),
    )

    /** A little-endian DCP file with [tags], values after the IFD. */
    private fun dcp(tags: List<Tag>): ByteArray {
        val sorted = tags.sortedBy { it.tag }
        val ifdSize = 2 + sorted.size * 12 + 4
        var dataAt = 8 + ifdSize
        val head = ByteBuffer.allocate(8 + ifdSize).order(ByteOrder.LITTLE_ENDIAN)
        head.put("IIRC".toByteArray(Charsets.ISO_8859_1)).putInt(8).putShort(sorted.size.toShort())
        val data = ByteArrayOutputStream()
        for (t in sorted) {
            head.putShort(t.tag.toShort()).putShort(t.type.toShort()).putInt(t.count)
            if (t.value.size <= 4) {
                head.put(t.value.copyOf(4))
            } else {
                head.putInt(dataAt)
                data.write(t.value)
                dataAt += t.value.size
            }
        }
        head.putInt(0)
        return head.array() + data.toByteArray()
    }

    /** A 2.5D map of [hues] x [sats] with every entry ([shift], [sat], [value]). */
    private fun uniformMap(hues: Int, sats: Int, shift: Float, sat: Float, value: Float) =
        FloatArray(hues * sats * 3) { i -> when (i % 3) { 0 -> shift; 1 -> sat; else -> value } }

    private fun parseCube(dcp: DcpProfile) = CubeLut.parse(dcp.toCube(17))

    @Test
    fun readsNamesAndTables() {
        val bytes = dcp(listOf(
            ascii(50708, "Nikon D750"),
            ascii(50936, "Camera Standard"),
            longs(50937, 6, 4, 1),
            floats(50938, uniformMap(6, 4, 0f, 1f, 1f)),
            floats(50940, floatArrayOf(0f, 0f, 1f, 1f)),
        ))
        assertTrue(DcpProfile.isDcp(bytes))
        val p = DcpProfile.parse(bytes)
        assertEquals("Nikon D750", p.cameraModel)
        assertEquals("Camera Standard", p.name)
        assertEquals(6, p.hueSatMap!!.hues)
        assertNull(p.lookTable)
        assertFalse(p.isEmpty)
        assertTrue(p.toCube(5).startsWith("TITLE \"Nikon D750 · Camera Standard\""))
    }

    @Test
    fun neutralProfileChangesNothing() {
        val p = DcpProfile.parse(dcp(listOf(longs(50937, 6, 4, 1), floats(50938, uniformMap(6, 4, 0f, 1f, 1f)))))
        val lut = parseCube(p)
        for (c in listOf(floatArrayOf(0.8f, 0.2f, 0.1f), floatArrayOf(0.5f, 0.5f, 0.5f), floatArrayOf(0.1f, 0.6f, 0.9f))) {
            val out = lut.sample(c[0], c[1], c[2])
            for (i in 0..2) assertEquals(c[i], out[i], 0.01f)
        }
    }

    @Test
    fun hueSaturationAndToneAreApplied() {
        // Less saturation everywhere: a red turns paler, gray stays gray.
        val pale = parseCube(DcpProfile.parse(dcp(listOf(longs(50937, 6, 4, 1), floats(50938, uniformMap(6, 4, 0f, 0.5f, 1f))))))
        val red = pale.sample(0.8f, 0.2f, 0.2f)
        assertTrue(red[1] > 0.3f && red[0] < 0.8f)
        val gray = pale.sample(0.5f, 0.5f, 0.5f)
        assertEquals(gray[0], gray[2], 0.01f)

        // A hue shift of +120 degrees turns red into green.
        val turned = parseCube(DcpProfile.parse(dcp(listOf(longs(50937, 6, 4, 1), floats(50938, uniformMap(6, 4, 120f, 1f, 1f))))))
        val green = turned.sample(0.8f, 0.1f, 0.1f)
        assertTrue(green[1] > green[0] && green[1] > green[2])

        // A brightening tone curve lifts middle gray and keeps it neutral.
        val bright = parseCube(DcpProfile.parse(dcp(listOf(floats(50940, floatArrayOf(0f, 0f, 0.18f, 0.3f, 1f, 1f))))))
        val mid = bright.sample(0.46f, 0.46f, 0.46f)
        assertTrue(mid[1] > 0.5f)
        assertEquals(mid[0], mid[2], 0.01f)
    }

    @Test
    fun theDaylightMapIsPreferred() {
        // Map 1 under tungsten (17) turns hues, map 2 under D65 (21) does nothing.
        val p = DcpProfile.parse(dcp(listOf(
            shorts(50778, 17), shorts(50779, 21),
            longs(50937, 6, 4, 1),
            floats(50938, uniformMap(6, 4, 120f, 1f, 1f)),
            floats(50939, uniformMap(6, 4, 0f, 1f, 1f)),
        )))
        val out = parseCube(p).sample(0.8f, 0.1f, 0.1f)
        assertTrue(out[0] > out[1])
    }

    @Test
    fun otherFilesAreRefused() {
        assertFalse(DcpProfile.isDcp("TITLE \"x\"\nLUT_3D_SIZE 2\n".toByteArray()))
        assertFalse(DcpProfile.isDcp(byteArrayOf(0x49, 0x49, 0x2A, 0, 8, 0, 0, 0)))
    }

    @Test
    fun readsTheColorMatricesOfBothLights() {
        val cm1 = doubleArrayOf(0.9, -0.3, -0.1, -0.4, 1.3, 0.1, -0.1, 0.2, 0.6)
        val cm2 = doubleArrayOf(0.7, -0.2, -0.05, -0.45, 1.25, 0.2, -0.08, 0.15, 0.7)
        val fm = doubleArrayOf(0.6, 0.25, 0.1, 0.25, 0.8, -0.05, 0.03, -0.1, 0.9)
        val bytes = dcp(listOf(
            ascii(50708, "Nikon D750"),
            srationals(50721, cm1), srationals(50722, cm2),
            shorts(50778, 17), shorts(50779, 21),
            srationals(50964, fm), srationals(50965, fm),
        ))
        val profile = DcpProfile.parse(bytes)
        val camera = profile.camera!!
        assertFalse(profile.isEmpty)
        assertEquals(cm1[4], camera.colorMatrix1[4], 1e-4)
        assertEquals(cm2[8], camera.colorMatrix2!![8], 1e-4)
        assertEquals(fm[0], camera.forwardMatrix1!![0], 1e-4)
        assertEquals(17, camera.illuminant1)
        assertEquals(21, camera.illuminant2)
        assertTrue(camera.matches("Nikon D750"))
    }
}
