// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.steve_linux.photograin.model.DevicePhoto

/**
 * The photos on the phone, for the Gallery tab. Reading them is the app's only permission and
 * it is optional: it is asked when the Gallery is opened, and without it photos are opened
 * through the system picker as before.
 */
object DevicePhotos {
    /** What to ask for: on Android 14 and later the person may also share only some photos. */
    val permissions: Array<String> = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    enum class Access { NONE, PARTIAL, FULL }

    fun access(context: Context): Access {
        fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 33 && granted(Manifest.permission.READ_MEDIA_IMAGES) -> Access.FULL
            Build.VERSION.SDK_INT < 33 && granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> Access.FULL
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.PARTIAL
            else -> Access.NONE
        }
    }

    /** The photos the app may see, newest first, at most [limit]. Empty without access. */
    fun query(context: Context, limit: Int = MAX): List<DevicePhoto> {
        if (access(context) == Access.NONE) return emptyList()
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DISPLAY_NAME,
        )
        val order = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        return runCatching {
            context.contentResolver.query(collection, columns, null, null, order)?.use { c ->
                val id = c.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val taken = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val added = c.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val bucket = c.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val name = c.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                buildList {
                    while (c.moveToNext() && size < limit) {
                        val millis = if (c.isNull(taken) || c.getLong(taken) <= 0L) c.getLong(added) * 1000L else c.getLong(taken)
                        add(
                            DevicePhoto(
                                uri = ContentUris.withAppendedId(collection, c.getLong(id)).toString(),
                                takenMillis = millis,
                                album = c.getString(bucket).orEmpty(),
                                name = c.getString(name).orEmpty(),
                            ),
                        )
                    }
                }
            }.orEmpty()
        }.onFailure { Log.w("DevicePhotos", "Cannot list photos", it) }.getOrDefault(emptyList())
    }

    /**
     * The address of every photo on the phone, without a limit, or null when that cannot be told
     * for sure: only some photos are shared with the app, the list cannot be read or is empty
     * (as while the system makes it again).
     */
    fun allUris(context: Context): Set<String>? {
        if (access(context) != Access.FULL) return null
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return runCatching {
            context.contentResolver.query(collection, arrayOf(MediaStore.Images.Media._ID), null, null, null)?.use { c ->
                buildSet { while (c.moveToNext()) add(ContentUris.withAppendedId(collection, c.getLong(0)).toString()) }
            }
        }.onFailure { Log.w("DevicePhotos", "Cannot list photos", it) }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    /** Enough for years of phone photos while keeping the grid quick to build. */
    const val MAX = 20_000
}
