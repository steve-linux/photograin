// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.SamePhoto
import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.PhotoAddresses
import io.github.steve_linux.photograin.model.PhotoFile
import io.github.steve_linux.photograin.model.PhotoRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoAddressesTest {
    private val photo = PhotoFile("IMG_1.jpg", 1000, 7)

    @Test
    fun anUnknownAddressIsItsOwnKey() {
        assertEquals("a", PhotoAddresses().keyOf("a"))
        assertFalse(PhotoAddresses().knows("a"))
    }

    @Test
    fun aSecondAddressLeadsToTheFirst() {
        val known = PhotoAddresses().join("a", photo, listOf("a"))
        assertEquals("a", known.find(photo.copy(name = "img_1.JPG")))
        assertNull(known.find(photo.copy(sum = 8)))
        val both = known.join("a", photo, listOf("b"))
        assertEquals("a", both.keyOf("b"))
        assertEquals("a", both.keyOf("a"))
        assertTrue(both.knows("a") && both.knows("b"))
    }

    @Test
    fun theGalleryTakesOverFromTheAddressesBefore() {
        val before = PhotoAddresses().join("a", photo, listOf("a")).join("a", photo, listOf("b"))
        val after = before.join("gallery", photo.copy(gallery = true), listOf("a"))
        for (address in listOf("a", "b", "gallery")) assertEquals("gallery", after.keyOf(address))
        assertEquals(setOf("gallery"), after.files.keys)
    }

    @Test
    fun joinedRecordsKeepWhatBothKnew() {
        val catalog = Catalog(photos = mapOf(
            "a" to PhotoRecord("content://a", keywords = listOf("sea")),
            "b" to PhotoRecord("content://b", keywords = listOf("sun"), concepts = listOf("dog"), conceptsVersion = 3),
        ))
        val joined = catalog.join("b", "a", "content://a")
        assertEquals(setOf("a"), joined.photos.keys)
        assertEquals(listOf("sea", "sun"), joined.keywords("a"))
        assertTrue(joined.analyzed("a", 3))
        assertEquals(joined, joined.join("b", "a", "content://a"))
    }

    @Test
    fun theChecksumIgnoresTheMetadataAndSeesThePixels() {
        val file = ByteArray(300_000) { (it * 31 / 7).toByte() }
        val sum = SamePhoto.checksum(file.inputStream(), file.size.toLong())
        // The GPS data blanked by the system.
        val blanked = file.copyOf().also { it.fill(0, 500, 900) }
        assertEquals(sum, SamePhoto.checksum(blanked.inputStream(), file.size.toLong()))
        val other = file.copyOf().also { it[file.size / 2 + 10]++ }
        assertNotEquals(sum, SamePhoto.checksum(other.inputStream(), file.size.toLong()))
        assertNull(SamePhoto.checksum(file.inputStream(), 600_000))
    }
}
