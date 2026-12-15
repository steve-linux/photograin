// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import io.github.steve_linux.photograin.model.PhotoLibraryQuery.ColorLabel
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.Flag

/**
 * The rating and color label of a photo as exported files carry them in XMP, the way Lightroom,
 * Bridge, darktable and digiKam store them: xmp:Rating (-1 for a rejected photo, the Bridge and
 * darktable convention) and xmp:Label with Lightroom's English color names. [IptcWriter] puts them
 * in the same XMP packet as the title, caption and keywords.
 */
data class XmpRating(val rating: Int, val label: ColorLabel) {
    /** The rdf:Description attributes, each starting on a new line; the xmp namespace is declared by the caller. */
    fun attributes(indent: String): String = buildString {
        if (rating != 0) append('\n').append(indent).append("xmp:Rating=\"").append(rating).append('"')
        label.xmpName?.let { append('\n').append(indent).append("xmp:Label=\"").append(it).append('"') }
    }

    companion object {
        const val NAMESPACE = "http://ns.adobe.com/xap/1.0/"

        /** What to write for a photo, or null when there is nothing; picks have no standard XMP property. */
        fun of(rating: Int, flag: Flag, label: ColorLabel): XmpRating? {
            val stars = if (flag == Flag.REJECT) -1 else rating.coerceIn(0, 5)
            return if (stars == 0 && label == ColorLabel.NONE) null else XmpRating(stars, label)
        }

        /** Reads xmp:Rating and xmp:Label back from a packet, as attributes or as elements. */
        fun parse(xmp: String): Pair<Int?, ColorLabel> {
            fun value(name: String): String? =
                Regex("xmp:$name\\s*=\\s*[\"']([^\"']*)[\"']").find(xmp)?.groupValues?.get(1)
                    ?: Regex("<xmp:$name>([^<]*)</xmp:$name>").find(xmp)?.groupValues?.get(1)
            return value("Rating")?.trim()?.toIntOrNull() to ColorLabel.fromXmp(value("Label"))
        }
    }
}
