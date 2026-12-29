// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import java.util.Locale
import kotlinx.serialization.Serializable

/**
 * The addresses under which the same photo was opened. One file has several: from the Gallery,
 * from the system's file picker, from another app. The photo's edit, rating and keywords are
 * filed under one key, and [keys] leads there from the keys of the other addresses.
 */
@Serializable
data class PhotoAddresses(
    /** From the key of an address to the key the photo is filed under; none for that one itself. */
    val keys: Map<String, String> = emptyMap(),
    /** What the photo filed under each key is, to know it again when it comes with another address. */
    val files: Map<String, PhotoFile> = emptyMap(),
) {
    fun keyOf(address: String): String = keys[address] ?: address

    /** Whether the address was already looked at. */
    fun knows(address: String): Boolean = address in keys || address in files

    /** The key under which [file] is already filed, if any; one of the Gallery comes first. */
    fun find(file: PhotoFile): String? = files.entries.filter { it.value.sameAs(file) }.sortedByDescending { it.value.gallery }.firstOrNull()?.key

    /** Files [file] under [key], and what was under [others] too. */
    fun join(key: String, file: PhotoFile, others: Collection<String>): PhotoAddresses {
        val gone = others.toSet() - key
        return PhotoAddresses(
            keys = keys.mapValues { if (it.value in gone) key else it.value } - key + gone.associateWith { key },
            files = files - gone + (key to file),
        )
    }
}

/**
 * What tells a photo from another: its name and size, and a checksum of some of its pixels, since
 * a camera's uncompressed RAW files are all of one size and its names start again after 9999.
 * [gallery] when filed under its address in the Gallery.
 */
@Serializable
data class PhotoFile(val name: String, val size: Long, val sum: Long, val gallery: Boolean = false) {
    fun sameAs(other: PhotoFile): Boolean =
        size == other.size && sum == other.sum && name.lowercase(Locale.ROOT) == other.name.lowercase(Locale.ROOT)
}
