// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.text.Normalizer
import java.util.Locale

/** Metadata only: searching does not decode photos or render their edits. Input is recent-first. */
object PhotoLibraryQuery {
    enum class Sort { RECENT, NAME, RATING }
    enum class Status { ALL, EDITED, UNEDITED }

    /** Lightroom's flags: a photo is picked, rejected or neither. */
    enum class Flag { NONE, PICK, REJECT }
    enum class FlagFilter { ALL, PICKED, UNFLAGGED, REJECTED }

    /**
     * Lightroom's color labels, with the names it writes in XMP (xmp:Label), so other programs
     * that read them, such as Lightroom, Bridge, darktable and digiKam, show the same color.
     */
    enum class ColorLabel(val xmpName: String?, val argb: Long) {
        NONE(null, 0x00000000),
        RED("Red", 0xFFE5484D),
        YELLOW("Yellow", 0xFFF5C518),
        GREEN("Green", 0xFF30A46C),
        BLUE("Blue", 0xFF3E8EF7),
        PURPLE("Purple", 0xFF8E4EC6),
        ;

        companion object {
            /** The label an XMP name stands for; the names are matched without regard to case. */
            fun fromXmp(name: String?): ColorLabel =
                entries.firstOrNull { it.xmpName != null && it.xmpName.equals(name?.trim(), ignoreCase = true) } ?: NONE
        }
    }

    /**
     * Which labels the library shows, as a set of [ColorLabel]s, any of which a photo may have.
     * Empty shows every photo; [ColorLabel.NONE] in it stands for photos without a label.
     */
    @JvmInline
    value class LabelFilter(val mask: Int = 0) {
        val isAll: Boolean get() = mask == 0
        operator fun contains(label: ColorLabel): Boolean = mask and (1 shl label.ordinal) != 0
        fun toggled(label: ColorLabel): LabelFilter = LabelFilter(mask xor (1 shl label.ordinal))
        fun accepts(label: ColorLabel): Boolean = isAll || label in this

        companion object {
            val ALL = LabelFilter(0)
            fun of(vararg labels: ColorLabel) = LabelFilter(labels.fold(0) { m, l -> m or (1 shl l.ordinal) })
        }
    }

    data class Entry(
        val key: String,
        val name: String,
        val version: String,
        val rating: Int,
        val edited: Boolean,
        val flag: Flag = Flag.NONE,
        /** More words a search finds the photo by: its keywords, albums and content. */
        val terms: String = "",
        val label: ColorLabel = ColorLabel.NONE,
        /** What the search pack found in the photo, null if it did not analyze it (see [SearchQuery]). */
        val concepts: List<String>? = null,
    )

    fun apply(
        entries: List<Entry>,
        query: String,
        minimumRating: Int,
        status: Status,
        sort: Sort,
        flags: FlagFilter = FlagFilter.ALL,
        labels: LabelFilter = LabelFilter.ALL,
        vocabulary: ContentVocabulary? = null,
    ): List<Entry> {
        val search = SearchQuery.parse(query, vocabulary)
        val filtered = entries.filter { entry ->
            entry.rating >= minimumRating && when (status) {
                Status.ALL -> true
                Status.EDITED -> entry.edited
                Status.UNEDITED -> !entry.edited
            } && when (flags) {
                FlagFilter.ALL -> true
                FlagFilter.PICKED -> entry.flag == Flag.PICK
                FlagFilter.UNFLAGGED -> entry.flag == Flag.NONE
                FlagFilter.REJECTED -> entry.flag == Flag.REJECT
            } && labels.accepts(entry.label) &&
                (search.isEmpty || search.matches(normalized(entry.name + " " + entry.version + " " + entry.terms), entry.concepts))
        }
        // Stable sorting keeps recent order for equal names or ratings and groups same-file versions.
        return when (sort) {
            Sort.RECENT -> filtered
            Sort.NAME -> filtered.sortedBy { normalized(it.name) }
            Sort.RATING -> filtered.sortedByDescending { it.rating }
        }
    }

    private fun normalized(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)
}
