// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.ClipInput
import io.github.steve_linux.photograin.model.ContentTag
import io.github.steve_linux.photograin.model.ContentVocabulary
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.SearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

class ContentSearchTest {
    private class Word(val id: String, val italian: List<String>, val english: List<String>, val axis: Int)

    // Four concepts on four axes of a 4-dimensional space: a photo's features along an axis are
    // how much it shows that concept. Each scores 0 +- 0.1 on photos without it.
    private val words = listOf(
        Word("people", listOf("persone", "persona", "gente"), listOf("people", "person"), 0),
        Word("man", listOf("uomo", "uomini"), listOf("man", "men"), 1),
        Word("woman", listOf("donna", "donne"), listOf("woman", "women"), 2),
        Word("dog", listOf("cane", "cani", "cucciolo"), listOf("dog", "dogs"), 3),
        Word("bw", listOf("bianco e nero", "monocromatico"), listOf("black and white"), 0),
        Word("child", listOf("bambino", "bambina", "bambini"), listOf("child", "girl"), 0),
    )

    private fun bytes(version: Int = 3, threshold: Float = 3f): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(ContentVocabulary.MAGIC)
            data.writeInt(ContentVocabulary.FORMAT)
            data.writeInt(version)
            data.writeInt(4)
            data.writeFloat(threshold)
            data.writeInt(words.size)
            for (w in words) {
                data.writeUTF(w.id)
                data.writeInt(w.italian.size)
                w.italian.forEach(data::writeUTF)
                data.writeInt(w.english.size)
                w.english.forEach(data::writeUTF)
                data.writeFloat(0f)
                data.writeFloat(0.1f)
                for (i in 0 until 4) data.writeFloat(if (i == w.axis) 1f else 0f)
            }
        }
        return out.toByteArray()
    }

    private val vocabulary = ContentVocabulary.read(ByteArrayInputStream(bytes()))

    @Test
    fun vocabularyIsRead() {
        assertEquals(3, vocabulary.version)
        assertEquals(3f, vocabulary.threshold)
        assertEquals(words.map { it.id }, vocabulary.concepts.map { it.id })
        assertEquals("Uomo", vocabulary.label("man", italian = true))
        assertEquals("Dog", vocabulary.label("dog", italian = false))
        assertNull(vocabulary.label("cat", italian = true))
        val damaged = bytes().also { it[0] = 0 }
        assertTrue(runCatching { ContentVocabulary.read(ByteArrayInputStream(damaged)) }.exceptionOrNull() is IOException)
    }

    @Test
    fun conceptsAboveTheThresholdAreFoundClearestFirst() {
        // Along "dog" 0.8, "man" 0.5: 8 and 5 deviations; "woman" 0.2 is 2, below the threshold.
        assertEquals(listOf("dog", "man"), vocabulary.found(floatArrayOf(0f, 0.5f, 0.2f, 0.8f)))
        // Only the direction counts: twice as long, the same.
        assertEquals(listOf("dog", "man"), vocabulary.found(floatArrayOf(0f, 1f, 0.4f, 1.6f)))
        assertTrue(vocabulary.found(FloatArray(4)).isEmpty())
    }

    @Test
    fun wordsFindTheirConceptsInEitherLanguageAndNumber() {
        for ((query, id) in listOf("cane" to "dog", "Cani" to "dog", "dogs" to "dog", "bambina" to "child", "BAMBINE" to "child", "uomini" to "man")) {
            val terms = SearchQuery.parse(query, vocabulary).terms
            assertEquals(query, 1, terms.size)
            assertEquals(query, setOf(id), terms[0].concepts)
        }
        // A phrase is one term, and so are its words joined by little words.
        val bw = SearchQuery.parse("foto in bianco e nero", vocabulary).terms
        assertEquals(listOf(listOf("foto"), listOf("bianco", "e", "nero")), bw.map { it.words })
        assertEquals(setOf("bw"), bw[1].concepts)
        // Little words alone are left out, unless they are all there is.
        assertEquals(listOf(listOf("cane"), listOf("donna")), SearchQuery.parse("il cane e la donna", vocabulary).terms.map { it.words })
        assertEquals(1, SearchQuery.parse("e", vocabulary).terms.size)
        assertTrue(SearchQuery.parse("   ", vocabulary).isEmpty)
    }

    @Test
    fun analyzedPhotosAreFoundByWhatTheyShowNotBySimilarWords() {
        val dog = listOf("dog")
        val woman = listOf("woman", "people")
        fun finds(query: String, text: String, concepts: List<String>?) =
            SearchQuery.parse(query, vocabulary).matches(SearchQuery.normalize(text), concepts)
        assertTrue(finds("cane", "IMG_1.jpg Camera", dog))
        assertFalse(finds("persone", "IMG_1.jpg Camera", dog))
        assertTrue(finds("persone", "IMG_2.jpg Camera", woman))
        // «uomo» is not inside «donna», but «man» is inside «woman»: only whole words count.
        assertFalse(finds("man", "IMG_2.jpg Camera woman", woman))
        assertFalse(finds("uomo", "IMG_2.jpg Camera", woman))
        // A word of the vocabulary still finds a photo by its names, at the start of a word.
        assertTrue(finds("cane", "Il cane di Anna.jpg", emptyList()))
        assertFalse(finds("cane", "Toscane.jpg", emptyList()))
        // Every term must match.
        assertTrue(finds("donna anna", "Anna.jpg", woman))
        assertFalse(finds("donna anna", "Marta.jpg", woman))
    }

    @Test
    fun photosNotAnalyzedByTheSearchPackAreFoundByTheirWords() {
        val query = SearchQuery.parse("montagna", vocabulary)
        assertTrue(query.matches(SearchQuery.normalize("IMG_1.jpg Montagne mountains"), null))
        // Without the pack's vocabulary every word is looked for in the names, as before.
        assertTrue(SearchQuery.parse("cane", null).matches("ritratto del cane", emptyList()))
    }

    @Test
    fun catalogKeepsWhatTheSearchPackFound() {
        val c = Catalog().setContent("k", "u", listOf(ContentTag.PEOPLE, ContentTag.SKY))
        assertTrue(c.analyzed("k", null))
        assertFalse(c.analyzed("k", 3))
        // The masks pack's names are searched until the search pack analyzes the photo.
        assertTrue("people" in c.searchText("k", "u") { it.name.lowercase() })
        val analyzed = c.setConcepts("k", "u", listOf("dog", "dog"), 3)
        assertEquals(listOf("dog"), analyzed.concepts("k"))
        assertTrue(analyzed.analyzed("k", 3))
        // A newer vocabulary analyzes the photo again.
        assertFalse(analyzed.analyzed("k", 4))
        assertFalse("people" in analyzed.searchText("k", "u") { it.name.lowercase() })
    }

    @Test
    fun theLibraryFindsPhotosByWhatTheyShow() {
        val entries = listOf(
            PhotoLibraryQuery.Entry("a", "IMG_1.jpg", "", 0, false, concepts = listOf("dog")),
            PhotoLibraryQuery.Entry("b", "IMG_2.jpg", "", 0, false, concepts = listOf("woman", "people")),
            PhotoLibraryQuery.Entry("c", "Cane.jpg", "", 0, false),
        )
        fun keys(query: String) = PhotoLibraryQuery.apply(
            entries, query, 0, PhotoLibraryQuery.Status.ALL, PhotoLibraryQuery.Sort.RECENT, vocabulary = vocabulary,
        ).map { it.key }
        assertEquals(listOf("a", "c"), keys("cane"))
        assertEquals(listOf("b"), keys("donna"))
        assertEquals(listOf("b"), keys("persone"))
        assertEquals(listOf("a", "b", "c"), keys(""))
    }

    @Test
    fun clipSeesTheMiddleSquareShrunkSmoothly() {
        // A 6 x 4 image whose middle 4 x 4 is grey and whose sides are red: only grey is left.
        val grey = 0xFF808080.toInt()
        val pixels = IntArray(24) { if (it % 6 == 0 || it % 6 == 5) 0xFFFF0000.toInt() else grey }
        val square = ClipInput.square(pixels, 6, 4, size = 2)
        assertEquals(4, square.size)
        assertTrue(square.all { it == grey })
        // A flat image stays flat however much it shrinks, and every pixel is opaque.
        val flat = ClipInput.resize(IntArray(512 * 384) { 0xFF336699.toInt() }, 512, 384, ClipInput.SIZE, ClipInput.SIZE)
        assertTrue(flat.all { it == 0xFF336699.toInt() })
    }

    @Test
    fun clipShrinksLikePillow() {
        // Pillow 13's Image.resize((2, 1), BICUBIC) of the 8 x 1 grey ramp 0, 32 ... 224 gives 54 and 170.
        val ramp = IntArray(8) { (0xFF shl 24) or ((it * 32) * 0x010101) }
        val out = ClipInput.resize(ramp, 8, 1, 2, 1)
        assertEquals(listOf(54, 170), out.map { it and 255 })
    }

    @Test
    fun theVocabularyHasNoRepeatsAndEveryConceptHasWords() {
        val file = File("../tools/clip/concepts.tsv").takeIf { it.isFile } ?: File("tools/clip/concepts.tsv")
        val rows = file.readLines().filter { it.isNotBlank() && !it.startsWith("#") }.map { it.split('\t') }
        val ids = rows.map { it[0] }
        assertEquals(ids.size, ids.toSet().size)
        for (row in rows) {
            assertTrue(row[0], row.size >= 4 && row[1].isNotBlank() && row[2].isNotBlank() && row[3].isNotBlank())
        }
    }
}
