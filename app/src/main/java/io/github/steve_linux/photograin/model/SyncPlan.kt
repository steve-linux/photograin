// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.model

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.Locale

/**
 * One photo's edits, rating, flag, color label and keywords as they travel through the sync folder. A photo
 * is known by [fingerprint], its file name and size, so the same photo on another phone, which
 * has another content URI there, still finds its edits.
 */
@Serializable
data class SyncedPhoto(
    val fingerprint: String,
    val name: String,
    val size: Long,
    val versions: List<SyncedVersion> = emptyList(),
    val rating: Int = 0,
    val flag: PhotoLibraryQuery.Flag = PhotoLibraryQuery.Flag.NONE,
    val keywords: List<String> = emptyList(),
    val label: PhotoLibraryQuery.ColorLabel = PhotoLibraryQuery.ColorLabel.NONE,
) {
    /** Whether there is anything to carry: a photo never touched has nothing. */
    val hasContent: Boolean
        get() = versions.isNotEmpty() || rating != 0 || flag != PhotoLibraryQuery.Flag.NONE ||
            label != PhotoLibraryQuery.ColorLabel.NONE || keywords.isNotEmpty()

    /** Both sides changed: every edit of both is kept, each once, and keywords are joined. */
    fun mergedWith(other: SyncedPhoto): SyncedPhoto {
        val recipes = versions.map { it.recipe }.toSet()
        val extra = other.versions.filter { it.recipe !in recipes }
        return copy(
            versions = versions + extra,
            rating = if (rating != 0) rating else other.rating,
            flag = if (flag != PhotoLibraryQuery.Flag.NONE) flag else other.flag,
            keywords = Catalog.cleanKeywords(keywords + other.keywords),
            label = if (label != PhotoLibraryQuery.ColorLabel.NONE) label else other.label,
        )
    }
}

/** A version of a photo's edit: its name and its recipe, as `EditState.toJson` writes it. */
@Serializable
data class SyncedVersion(val name: String? = null, val recipe: String)

/** An album in the sync folder: its photos by fingerprint. */
@Serializable
data class SyncedAlbum(val id: String, val name: String, val photos: List<String> = emptyList()) {
    fun mergedWith(other: SyncedAlbum): SyncedAlbum = copy(photos = (photos + other.photos).distinct())
}

/**
 * The list of what the sync folder holds, item name to the checksum of its contents. [id] is
 * made with the list: another one means that the list was lost and started again since.
 */
@Serializable
data class SyncIndex(val format: Int = 1, val items: Map<String, String> = emptyMap(), val id: String = "")

/**
 * A three-way comparison of the items on the phone, in the sync folder and as both were at
 * the last sync, as file synchronizers do: an item that changed on one side only is copied
 * to the other, one that changed on both is merged.
 */
object SyncPlan {
    enum class Action { NONE, UPLOAD, DOWNLOAD, DELETE_REMOTE, DELETE_LOCAL, MERGE }

    /**
     * What to do with each item. The maps go from item name to checksum; [base] is the state
     * of the last sync. Items for which [canDelete] is false are never deleted: missing on one
     * side means unknown there, not removed (a photo not on this phone keeps its edits).
     *
     * With [remoteLost] the folder's list is not the one of the last sync (it was emptied, or its
     * list deleted): what it lacks was not removed on another phone, so it is sent again and
     * nothing is deleted here.
     */
    fun plan(
        base: Map<String, String>,
        local: Map<String, String>,
        remote: Map<String, String>,
        remoteLost: Boolean = false,
        canDelete: (String) -> Boolean = { true },
    ): Map<String, Action> = (local.keys + remote.keys).associateWith { key ->
        val l = local[key]
        val r = remote[key]
        val b = base[key]
        when {
            l == r -> Action.NONE
            l == null -> if (r == b && canDelete(key)) Action.DELETE_REMOTE else Action.DOWNLOAD
            r == null -> if (l == b && !remoteLost && canDelete(key)) Action.DELETE_LOCAL else Action.UPLOAD
            l == b -> Action.DOWNLOAD
            r == b -> Action.UPLOAD
            else -> Action.MERGE
        }
    }

    /** Whether the folder's list, whose id is now [id], is another than the one seen at the last sync as [last]. */
    fun isLost(last: String?, id: String?): Boolean = id == null || (!last.isNullOrEmpty() && id.isNotEmpty() && id != last)

    /** A photo's name in the sync folder, from its file name and size. */
    fun fingerprint(name: String, size: Long): String = hash("${name.lowercase(Locale.ROOT)}|$size").take(24)

    fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    const val PHOTO = "photo-"
    const val ALBUM = "album-"
}
