// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import java.text.Normalizer
import java.util.Locale

/** A collection of photos the person made, like Lightroom's albums. [photos] are content URIs as text. */
@Serializable
data class Album(
    val id: String,
    val name: String,
    val photos: List<String> = emptyList(),
    /** When the album last changed, for syncing. */
    val modified: Long = 0,
    /** Photos of the album that sync brought from another phone and that are not on this one, by fingerprint. */
    val elsewhere: List<String> = emptyList(),
)

/**
 * What Photograin knows about one photo besides its edit: the keywords the person gave it and
 * what it shows. [content] is what the masks pack found, [concepts] what the search pack found
 * (ids of its [ContentVocabulary], the clearest first, as of vocabulary [conceptsVersion]); each
 * is null until the photo is analyzed by that pack.
 */
@Serializable
data class PhotoRecord(
    val uri: String,
    val keywords: List<String> = emptyList(),
    val content: List<ContentTag>? = null,
    /** When the keywords last changed, for syncing. */
    val modified: Long = 0,
    val concepts: List<String>? = null,
    val conceptsVersion: Int = 0,
)

/**
 * The albums, keywords and found content of the photos, kept by the app. [photos] are keyed as
 * the recipes are (see `RecipeStore.keyOf`). Every change returns a new catalog.
 */
@Serializable
data class Catalog(
    val albums: List<Album> = emptyList(),
    val photos: Map<String, PhotoRecord> = emptyMap(),
) {
    fun album(id: String): Album? = albums.firstOrNull { it.id == id }

    fun record(key: String): PhotoRecord? = photos[key]

    fun keywords(key: String): List<String> = photos[key]?.keywords.orEmpty()

    fun content(key: String): List<ContentTag>? = photos[key]?.content

    /** What the search pack found in the photo [key], null if it was not analyzed by it. */
    fun concepts(key: String): List<String>? = photos[key]?.concepts

    /**
     * Whether the photo [key] is analyzed: by the search pack's vocabulary [searchVersion] when
     * that pack is installed (not null), otherwise by the masks pack.
     */
    fun analyzed(key: String, searchVersion: Int?): Boolean {
        val record = photos[key] ?: return false
        return if (searchVersion != null) record.concepts != null && record.conceptsVersion == searchVersion else record.content != null
    }

    /** The albums that hold [uri], in the albums' order. */
    fun albumsOf(uri: String): List<Album> = albums.filter { uri in it.photos }

    /** Every keyword in use, the most used first, then by name. */
    fun allKeywords(): List<String> = photos.values.flatMap { it.keywords }.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { normalize(it.key) })
        .map { it.key }

    fun createAlbum(id: String, name: String, photos: List<String> = emptyList(), now: Long): Catalog =
        copy(albums = albums + Album(id, cleanName(name), photos.distinct(), now))

    fun renameAlbum(id: String, name: String, now: Long): Catalog =
        changeAlbum(id) { it.copy(name = cleanName(name), modified = now) }

    fun deleteAlbum(id: String): Catalog = copy(albums = albums.filter { it.id != id })

    /** Adds [uris] to the album, at its end and once each. */
    fun addToAlbum(id: String, uris: List<String>, now: Long): Catalog = changeAlbum(id) { album ->
        val added = uris.distinct().filter { it !in album.photos }
        if (added.isEmpty()) album else album.copy(photos = album.photos + added, modified = now)
    }

    fun removeFromAlbum(id: String, uris: Collection<String>, now: Long): Catalog = changeAlbum(id) { album ->
        if (album.photos.none { it in uris }) album else album.copy(photos = album.photos - uris.toSet(), modified = now)
    }

    /** The photo under the key [from] is the one under [to], at [uri]: one record is left, with what both knew. */
    fun join(from: String, to: String, uri: String): Catalog {
        val gone = photos[from] ?: return this
        val kept = photos[to]
        val record = if (kept == null) gone.copy(uri = uri) else kept.copy(
            keywords = cleanKeywords(kept.keywords + gone.keywords),
            content = kept.content ?: gone.content,
            modified = maxOf(kept.modified, gone.modified),
            concepts = kept.concepts ?: gone.concepts,
            conceptsVersion = if (kept.concepts != null) kept.conceptsVersion else gone.conceptsVersion,
        )
        return copy(photos = photos - from + (to to record))
    }

    /** Sets the keywords of the photo [uri] (keyed [key]), cleaned and without repeats. */
    fun setKeywords(key: String, uri: String, keywords: List<String>, now: Long): Catalog {
        val clean = cleanKeywords(keywords)
        val old = photos[key] ?: PhotoRecord(uri)
        if (old.keywords == clean) return this
        return copy(photos = photos + (key to old.copy(keywords = clean, modified = now)))
    }

    /** Adds [added] to and removes [removed] from the keywords of each photo, for several photos at once. */
    fun editKeywords(photosByKey: Map<String, String>, added: List<String>, removed: List<String>, now: Long): Catalog {
        var next = this
        val gone = removed.map(::normalize).toSet()
        for ((key, uri) in photosByKey) {
            val kept = next.keywords(key).filter { normalize(it) !in gone }
            next = next.setKeywords(key, uri, kept + added, now)
        }
        return next
    }

    fun setContent(key: String, uri: String, content: List<ContentTag>): Catalog {
        val old = photos[key] ?: PhotoRecord(uri)
        return copy(photos = photos + (key to old.copy(uri = uri, content = content.distinct().sorted())))
    }

    fun setConcepts(key: String, uri: String, concepts: List<String>, version: Int): Catalog {
        val old = photos[key] ?: PhotoRecord(uri)
        return copy(photos = photos + (key to old.copy(uri = uri, concepts = concepts.distinct(), conceptsVersion = version)))
    }

    /**
     * The words a search can match for the photo [uri] (keyed [key]): its keywords, its
     * albums' names and, through [contentTerms], the names of what the masks pack found in it.
     * Those are left out once the search pack analyzed the photo: its concepts are searched
     * apart (see [SearchQuery]), and the masks pack took a dog for a person.
     */
    fun searchText(key: String, uri: String, contentTerms: (ContentTag) -> String): String = buildString {
        photos[key]?.let { record ->
            record.keywords.forEach { append(it).append(' ') }
            if (record.concepts == null) record.content?.forEach { append(contentTerms(it)).append(' ') }
        }
        albumsOf(uri).forEach { append(it.name).append(' ') }
    }

    private fun changeAlbum(id: String, change: (Album) -> Album): Catalog =
        copy(albums = albums.map { if (it.id == id) change(it) else it })

    companion object {
        /** At most this long, so a keyword stays a word or two rather than a note. */
        const val MAX_KEYWORD = 40

        fun cleanName(name: String): String = name.trim().replace(Regex("\\s+"), " ").take(60)

        /** Trimmed, without empty ones and without repeats that differ only in case or accents. */
        fun cleanKeywords(keywords: List<String>): List<String> {
            val seen = mutableSetOf<String>()
            return keywords.flatMap { it.split(',', ';') }
                .map { it.trim().replace(Regex("\\s+"), " ").take(MAX_KEYWORD) }
                .filter { it.isNotEmpty() && seen.add(normalize(it)) }
        }

        /** Lower case without accents, as searches compare words. */
        fun normalize(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
    }
}
