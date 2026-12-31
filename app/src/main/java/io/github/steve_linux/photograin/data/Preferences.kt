// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.CopiedAdjustments
import kotlinx.serialization.json.Json

/** Recently edited photos and the copied adjustments, kept in SharedPreferences. */
class Preferences(private val context: Context) {
    private val prefs = context.getSharedPreferences("photograin", Context.MODE_PRIVATE)

    init {
        SamePhoto.load(context)
    }

    fun recents(): List<Uri> =
        prefs.getString(KEY_RECENTS, null)?.split('\n')?.filter { it.isNotBlank() }?.map(Uri::parse).orEmpty()

    /**
     * Moves [uri] to the top of the recents and keeps read access to it across restarts when
     * possible, by another of the photo's addresses if need be (see [SamePhoto.lasting]). Call it
     * off the main thread.
     */
    fun addRecent(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val kept = SamePhoto.lasting(context, uri)
        // Kept in the catalog too, so sync still knows the photo once it leaves the recents.
        SamePhoto.remember(context, kept)
        changeRecents { list -> (listOf(kept) + list.filter { keyOf(it) != keyOf(uri) }).take(MAX_RECENTS) }
    }

    /** Gives the recents that can no longer be read an address that can, where one is known. */
    fun renewRecents() {
        val now = recents().associateWith { SamePhoto.lasting(context, it) }
        // A photo may have been opened meanwhile: the list is read again.
        changeRecents { list -> list.map { now[it] ?: it }.distinct() }
    }

    fun removeRecent(uri: Uri) = changeRecents { list -> list.filter { it != uri } }

    /** Several screens have their own [Preferences]: one change at a time. */
    private fun changeRecents(change: (List<Uri>) -> List<Uri>) = synchronized(recentsLock) {
        val before = recents()
        val now = change(before)
        if (now != before) prefs.edit().putString(KEY_RECENTS, now.joinToString("\n")).apply()
    }

    /** A rating belongs to the source photo and is shared by its edit versions. */
    fun rating(uri: Uri): Int = prefs.getInt(ratingKey(uri), 0).coerceIn(0, 5)

    fun setRating(uri: Uri, stars: Int) {
        require(stars in 0..5)
        val key = ratingKey(uri)
        prefs.edit().apply {
            if (stars == 0) remove(key) else putInt(key, stars)
        }.apply()
    }

    private fun keyOf(uri: Uri): String = RecipeStore.keyOf(uri.toString())

    private fun ratingKey(uri: Uri): String = "rating_" + keyOf(uri)

    /** The photo filed under the key [from] is the one under [to]: its rating, flag and label go there, unless it has its own. */
    internal fun joinMarks(from: String, to: String) {
        val all = prefs.all
        prefs.edit().apply {
            for (mark in listOf("rating_", "flag_", "label_")) {
                val value = all[mark + from] ?: continue
                if (mark + to !in all) if (value is Int) putInt(mark + to, value) else putString(mark + to, value as String)
                remove(mark + from)
            }
        }.apply()
    }

    /** Picked or rejected, like the rating shared by all versions of the photo. */
    fun flag(uri: Uri): PhotoLibraryQuery.Flag =
        PhotoLibraryQuery.Flag.entries.getOrNull(prefs.getInt(flagKey(uri), 0)) ?: PhotoLibraryQuery.Flag.NONE

    fun setFlag(uri: Uri, flag: PhotoLibraryQuery.Flag) {
        val key = flagKey(uri)
        prefs.edit().apply {
            if (flag == PhotoLibraryQuery.Flag.NONE) remove(key) else putInt(key, flag.ordinal)
        }.apply()
    }

    private fun flagKey(uri: Uri): String = "flag_" + RecipeStore.keyOf(uri.toString())

    /** The color label, kept by its XMP name and shared by all versions of the photo, like the rating. */
    fun label(uri: Uri): PhotoLibraryQuery.ColorLabel =
        PhotoLibraryQuery.ColorLabel.fromXmp(prefs.getString(labelKey(uri), null))

    fun setLabel(uri: Uri, label: PhotoLibraryQuery.ColorLabel) {
        val key = labelKey(uri)
        prefs.edit().apply {
            if (label.xmpName == null) remove(key) else putString(key, label.xmpName)
        }.apply()
    }

    private fun labelKey(uri: Uri): String = "label_" + RecipeStore.keyOf(uri.toString())

    /** Whether the permission to notify was asked for. */
    var notificationsAsked: Boolean
        get() = prefs.getBoolean(KEY_NOTIFICATIONS, false)
        set(value) = prefs.edit().putBoolean(KEY_NOTIFICATIONS, value).apply()

    /** The copied adjustments as they are stored. */
    val copiedText: String? get() = prefs.getString(KEY_COPIED, null)

    var copiedAdjustments: CopiedAdjustments?
        get() = prefs.getString(KEY_COPIED, null)?.let {
            CopiedAdjustments.decode(json, it)
        }
        set(value) {
            prefs.edit().apply {
                if (value == null) remove(KEY_COPIED) else putString(KEY_COPIED, json.encodeToString(CopiedAdjustments.serializer(), value))
            }.apply()
        }

    /** Whether the home screen tip about saving presets was closed. */
    var presetTipDismissed: Boolean
        get() = prefs.getBoolean(KEY_PRESET_TIP, false)
        set(value) = prefs.edit().putBoolean(KEY_PRESET_TIP, value).apply()

    /** The vectorscope floating over the photo in the editor: shown or not, where it is and how big. */
    var scopeFloating: Boolean
        get() = prefs.getBoolean(KEY_SCOPE_ON, false)
        set(value) = prefs.edit().putBoolean(KEY_SCOPE_ON, value).apply()

    /** Its place, each axis 0..1 across the room the photo area leaves it. */
    var scopePlace: Pair<Float, Float>
        get() = prefs.getFloat(KEY_SCOPE_X, 1f) to prefs.getFloat(KEY_SCOPE_Y, 0f)
        set(value) = prefs.edit().putFloat(KEY_SCOPE_X, value.first).putFloat(KEY_SCOPE_Y, value.second).apply()

    /** Its side, in dp. */
    var scopeSize: Float
        get() = prefs.getFloat(KEY_SCOPE_SIZE, 0f)
        set(value) = prefs.edit().putFloat(KEY_SCOPE_SIZE, value).apply()

    private companion object {
        const val KEY_SCOPE_ON = "scope_floating"
        const val KEY_SCOPE_X = "scope_x"
        const val KEY_SCOPE_Y = "scope_y"
        const val KEY_SCOPE_SIZE = "scope_size"
        const val KEY_NOTIFICATIONS = "notifications_asked"
        const val KEY_RECENTS = "recents"
        const val KEY_COPIED = "copied_adjustments"
        const val KEY_PRESET_TIP = "preset_tip_dismissed"
        const val MAX_RECENTS = 24
        val recentsLock = Any()
        val json = Json { ignoreUnknownKeys = true }
    }
}
