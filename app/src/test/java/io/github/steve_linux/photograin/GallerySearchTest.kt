package io.github.steve_linux.photograin

import io.github.steve_linux.photograin.data.GallerySearch
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.model.SearchQuery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class GallerySearchTest {
    @Test
    fun keyIsTheSameAsBefore() {
        // Keys name files already saved on phones: writing them faster must not change them.
        val uri = "content://media/external/images/media/42"
        val old = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(old, RecipeStore.keyOf(uri))
        assertEquals(old, GallerySearch().key(uri))
    }

    @Test
    fun matchesEveryWordWithoutAccentsOrCase() {
        val search = GallerySearch()
        val words = GallerySearch.words("  NICOLÒ   mare ")
        assertEquals(listOf("nicolo", "mare"), words)
        val query = SearchQuery.parse("  NICOLÒ   mare ", null)
        assertTrue(search.matches(query, "p1", "IMG_1.jpg Camera Mare Nicolò Rossi", null))
        assertFalse(search.matches(query, "p2", "IMG_2.jpg Camera Nicolò", null))
        assertTrue(GallerySearch.words("   ").isEmpty())
    }

    @Test
    fun findsSingularAndPlural() {
        val search = GallerySearch()
        val text = "IMG_1.jpg Montagne mountains Alberi Laghi Barche trees beaches"
        for (word in listOf("montagna", "montagne", "mountain", "albero", "lago", "barca", "tree", "beach", "Montagna")) {
            assertTrue(word, search.matches(SearchQuery.parse(word, null), "p1", text, null))
        }
        assertTrue(search.matches(SearchQuery.parse("alberi", null), "p2", "IMG_2.jpg Albero", null))
        assertFalse(search.matches(SearchQuery.parse("cielo", null), "p1", text, null))
        // Words too short to have a useful stem stay whole.
        assertEquals("re", GallerySearch.stem("re"))
        assertEquals("sky", GallerySearch.stem("sky"))
        assertEquals("montagn", GallerySearch.stem("montagna"))
        assertEquals("lag", GallerySearch.stem("laghi"))
    }

    @Test
    fun aChangedTextIsWorkedOutAgain() {
        val search = GallerySearch()
        val query = SearchQuery.parse("anna", null)
        assertFalse(search.matches(query, "p1", "IMG_1.jpg", null))
        // The photo was given a person's name since: the remembered text must not hide it.
        assertTrue(search.matches(query, "p1", "IMG_1.jpg Anna", null))
        assertEquals("img_1.jpg anna", search.text("p1", "IMG_1.jpg Anna"))
    }

    @Test
    fun progressRunsUntilEveryPhotoIsLookedAt() {
        assertTrue(GallerySearch.Progress(listOf("a"), emptyList(), 3, 10).running)
        assertFalse(GallerySearch.Progress(listOf("a"), emptyList(), 10, 10).running)
    }
}
