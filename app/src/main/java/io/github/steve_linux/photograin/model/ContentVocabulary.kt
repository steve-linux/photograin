// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.sqrt

/**
 * The things the content search can find in a photo, from the search pack (see
 * [ModelPack.SEARCH] and docs/MODELS.md): for each concept, the Italian and English words that
 * find it and the CLIP text features it is compared with. A photo shows a concept when the
 * cosine between its CLIP image features and the concept's features, measured against how that
 * concept scores on photos that do not show it ([Concept.mean], [Concept.deviation]), reaches
 * [threshold] deviations.
 *
 * The words are matched whole, singular or plural (see [SearchQuery]): «uomo» does not find a
 * «donna» the way a search inside the names did.
 */
class ContentVocabulary(
    /** Changes whenever the concepts or their features change, so photos get analyzed again. */
    val version: Int,
    val threshold: Float,
    val concepts: List<Concept>,
) {
    class Concept(
        val id: String,
        val italian: List<String>,
        val english: List<String>,
        val mean: Float,
        val deviation: Float,
        val features: FloatArray,
    )

    private val byId = concepts.associateBy { it.id }

    /** Each word or phrase of the concepts, as [SearchQuery.key] spells it, with the concepts it finds. */
    internal val words: Map<String, Set<String>> = buildMap<String, MutableSet<String>> {
        for (c in concepts) for (w in c.italian + c.english) {
            val key = SearchQuery.key(SearchQuery.tokens(w))
            if (key.isNotEmpty()) getOrPut(key) { mutableSetOf() } += c.id
        }
    }

    /** The longest phrase of the vocabulary, in words. */
    internal val longest: Int = words.keys.maxOfOrNull { it.count { ch -> ch == ' ' } + 1 } ?: 1

    /** What the person reads for concept [id]: its first Italian or English word, capitalized. */
    fun label(id: String, italian: Boolean): String? {
        val c = byId[id] ?: return null
        val word = (if (italian) c.italian else c.english).firstOrNull() ?: c.id
        return word.replaceFirstChar { it.uppercaseChar() }
    }

    /** How strongly [features] (any length) show [concept], in deviations above photos that do not. */
    fun score(features: FloatArray, concept: Concept): Float {
        require(features.size == concept.features.size) { "Expected ${concept.features.size} features, got ${features.size}" }
        var dot = 0.0
        var norm = 0.0
        for (i in features.indices) {
            dot += features[i] * concept.features[i]
            norm += features[i] * features[i]
        }
        if (norm == 0.0) return Float.NEGATIVE_INFINITY
        return ((dot / sqrt(norm) - concept.mean) / concept.deviation).toFloat()
    }

    /** The concepts [features] show, the clearest first. */
    fun found(features: FloatArray): List<String> = concepts
        .map { it to score(features, it) }
        .filter { it.second >= threshold }
        .sortedByDescending { it.second }
        .map { it.first.id }

    companion object {
        /** "PGCV": a Photograin content vocabulary. */
        const val MAGIC = 0x50474356
        const val FORMAT = 1

        /**
         * Reads the vocabulary as tools/clip/build_pack.py writes it: big endian, strings as
         * Java's DataOutput writes them.
         */
        fun read(input: InputStream): ContentVocabulary {
            val data = DataInputStream(input.buffered())
            if (data.readInt() != MAGIC) throw IOException("Not a content vocabulary")
            val format = data.readInt()
            if (format != FORMAT) throw IOException("Unknown vocabulary format $format")
            val version = data.readInt()
            val dimensions = data.readInt()
            val threshold = data.readFloat()
            val count = data.readInt()
            if (dimensions !in 1..4096 || count !in 0..100_000) throw IOException("Bad vocabulary")
            fun strings() = List(data.readInt().also { if (it !in 0..1000) throw IOException("Bad vocabulary") }) { data.readUTF() }
            val concepts = List(count) {
                val id = data.readUTF()
                val italian = strings()
                val english = strings()
                val mean = data.readFloat()
                val deviation = data.readFloat()
                if (!(deviation > 0f)) throw IOException("Bad deviation for $id")
                Concept(id, italian, english, mean, deviation, FloatArray(dimensions) { data.readFloat() })
            }
            return ContentVocabulary(version, threshold, concepts)
        }
    }
}

/**
 * A search of the photos by name and by content: the [terms] that must all match. A term that
 * names concepts of the [ContentVocabulary] matches a photo analyzed by the search pack when the
 * photo shows one of them, or when the word starts a word of the photo's names; every other
 * term matches as before, anywhere inside the names, singular or plural (see [stem]).
 */
class SearchQuery private constructor(val terms: List<Term>) {
    /** The [words] of a term (one, or a phrase) and the concepts they name, if any. */
    class Term(val words: List<String>, val concepts: Set<String>)

    val isEmpty: Boolean get() = terms.isEmpty()

    /**
     * Whether a photo matches: [text] is its names, keywords and the like as [normalize] gives
     * them; [concepts] what the search pack found in it, null if it was not analyzed by it.
     */
    fun matches(text: String, concepts: Collection<String>?): Boolean = terms.all { term ->
        if (term.concepts.isNotEmpty() && concepts != null) {
            term.concepts.any { it in concepts } || term.words.all { startsWord(text, stem(it)) }
        } else {
            term.words.all { stem(it) in text }
        }
    }

    companion object {
        val EMPTY = SearchQuery(emptyList())

        /** Little words that say nothing about a photo, left out unless they are part of a phrase. */
        private val STOP = setOf(
            "a", "al", "alla", "allo", "ai", "agli", "alle", "con", "d", "da", "dal", "dalla", "de", "del", "della",
            "dei", "delle", "degli", "di", "e", "ed", "i", "il", "in", "l", "la", "le", "lo", "gli", "nel", "nella",
            "o", "per", "su", "sul", "sulla", "tra", "fra", "un", "una", "uno", "an", "and", "at", "by", "for", "of",
            "on", "or", "the", "to", "with",
        )

        /** [value] without accents or capitals, as searches compare it. */
        fun normalize(value: String): String = Catalog.normalize(value)

        /** The words of [value], normalized; apostrophes part them too, so «d'epoca» is «d» «epoca». */
        fun tokens(value: String): List<String> =
            normalize(value).split(Regex("[\\s'’`]+")).filter { it.isNotEmpty() }

        /** How the vocabulary keys a word or phrase: each word by its [stem]. */
        fun key(words: List<String>): String = words.joinToString(" ") { stem(it) }

        /**
         * The search for [query]: with a [vocabulary], its words and phrases that name concepts
         * become terms that look at what the photos show.
         */
        fun parse(query: String, vocabulary: ContentVocabulary?): SearchQuery {
            val tokens = tokens(query)
            if (tokens.isEmpty()) return EMPTY
            val terms = ArrayList<Term>()
            var i = 0
            while (i < tokens.size) {
                var taken = 0
                var concepts: Set<String> = emptySet()
                if (vocabulary != null) {
                    // The longest phrase of the vocabulary that starts here.
                    for (n in minOf(vocabulary.longest, tokens.size - i) downTo 1) {
                        val found = vocabulary.words[key(tokens.subList(i, i + n))]
                        if (found != null) {
                            taken = n
                            concepts = found
                            break
                        }
                    }
                }
                if (taken == 0) {
                    taken = 1
                    // A little word alone says nothing, unless it is all there is.
                    if (tokens[i] in STOP && tokens.any { it !in STOP }) {
                        i++
                        continue
                    }
                }
                terms += Term(tokens.subList(i, i + taken).toList(), concepts)
                i += taken
            }
            return SearchQuery(terms)
        }

        /**
         * [word] without the ending that changes between singular and plural in Italian and
         * English (a final s, then final vowels, and the h of «-chi», «-ghe» and the like), so
         * that it is found in either form. Short words stay as they are: their stem would be
         * found in too many others.
         */
        fun stem(word: String): String {
            if (word.length < 4) return word
            var end = word.length
            if (word[end - 1] == 's') end--
            while (end > 0 && word[end - 1] in "aeiouy") end--
            if (end >= 2 && word[end - 1] == 'h' && word[end - 2] in "cg") end--
            return if (end >= 3) word.substring(0, end) else word
        }

        /** Whether [part] is in [text] at the start of a word. */
        fun startsWord(text: String, part: String): Boolean {
            var from = 0
            while (true) {
                val at = text.indexOf(part, from)
                if (at < 0) return false
                if (at == 0 || !text[at - 1].isLetterOrDigit()) return true
                from = at + 1
            }
        }
    }
}
