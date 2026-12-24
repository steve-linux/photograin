package io.github.steve_linux.photograin.data

import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.DevicePhoto
import io.github.steve_linux.photograin.model.SearchQuery
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds the Gallery's photos by words. Working out what a photo can be found by (its key and its
 * text without accents or capitals) is the slow part, so it is remembered for each photo: only
 * the first search after the app starts, and photos whose names, keywords or people change since,
 * pay for it, and every later search is a quick look through what was already worked out.
 */
class GallerySearch {
    private val keys = ConcurrentHashMap<String, String>()
    private val texts = ConcurrentHashMap<String, Text>()

    private class Text(val raw: String, val normalized: String)

    /** The key [uri]'s edits and catalog record are kept under. */
    fun key(uri: String): String = keys.getOrPut(uri) { RecipeStore.keyOf(uri) }

    /** [raw], what [uri] can be found by, as searches compare it. */
    fun text(uri: String, raw: String): String {
        texts[uri]?.let { if (it.raw == raw) return it.normalized }
        return Catalog.normalize(raw).also { texts[uri] = Text(raw, it) }
    }

    /**
     * Whether [query] matches [uri], found by [raw] and showing [concepts] (null if the search
     * pack did not analyze it): «montagna» finds «Montagne», «albero» finds «alberi», «cane»
     * finds the photos that show a dog.
     */
    fun matches(query: SearchQuery, uri: String, raw: String, concepts: Collection<String>?): Boolean =
        query.matches(text(uri, raw), concepts)

    /** How far a search for [words] is: the photos found in the first [done] of [total]. */
    data class Progress(val words: List<String>, val found: List<DevicePhoto>, val done: Int, val total: Int) {
        val running: Boolean get() = done < total
    }

    companion object {
        /** One for the whole app, so what it worked out lasts while the Gallery comes and goes. */
        val shared = GallerySearch()

        /** The words of [query] as searches compare them; none for a blank query. */
        fun words(query: String): List<String> =
            Catalog.normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }

        /** See [SearchQuery.stem]. */
        fun stem(word: String): String = SearchQuery.stem(word)
    }
}
