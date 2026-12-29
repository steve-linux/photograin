// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.steve_linux.photograin.model.ExportTemplates
import io.github.steve_linux.photograin.model.NameFields
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where exported photos go, following [AppSettings.saveLocation]. */
object ExportDestination {
    const val FOLDER_NAME = "Photograin"
    private const val TAG = "ExportDestination"

    /** Whether [settings] name a place to save without asking the user. */
    fun isAutomatic(settings: AppSettings): Boolean = when (settings.saveLocation) {
        SaveLocation.PICTURES -> Build.VERSION.SDK_INT >= 29
        SaveLocation.FOLDER -> settings.folder != null
        SaveLocation.ASK -> false
    }

    /**
     * The name for an export with [options]: from its file name template when it has one that
     * gives a usable name, otherwise as the settings' [naming] says.
     */
    fun fileName(original: String?, naming: FileNaming, options: ExportOptions, fields: NameFields = NameFields(original)): String {
        val templated = options.nameTemplate.takeIf { it.isNotBlank() }
            ?.let { ExportTemplates.fileName(it, fields.copy(original = original)) }
        return if (templated != null) "$templated.${options.format.extension}" else fileName(original, naming, options.format, fields.now)
    }

    fun fileName(original: String?, naming: FileNaming, format: ExportFormat, now: Date = Date()): String {
        val base = when (naming) {
            FileNaming.ORIGINAL ->
                (original?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "photo") + "_photograin"
            FileNaming.DATE -> "Photograin_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(now)
        }
        return "$base.${format.extension}"
    }

    /**
     * Creates the file to write into, or null when the user has to pick one: the setting is
     * [SaveLocation.ASK], the folder is gone, or the system refused the file type.
     * Call [finish] once the file is written, or [discard] if writing failed.
     */
    fun create(context: Context, settings: AppSettings, name: String, format: ExportFormat): Uri? =
        create(context, settings, name, format.mimeType)

    /** As above, for a file type that is not an export format, such as a DNG. */
    fun create(context: Context, settings: AppSettings, name: String, mimeType: String): Uri? = when (settings.saveLocation) {
        SaveLocation.PICTURES -> if (Build.VERSION.SDK_INT >= 29) inPictures(context, name, mimeType) else null
        SaveLocation.FOLDER -> settings.folder?.let { createInTree(context, it, name, mimeType) }
        SaveLocation.ASK -> null
    }

    /** A new document in a folder picked with ACTION_OPEN_DOCUMENT_TREE; the provider renames it if taken. */
    fun createInTree(context: Context, tree: Uri, name: String, format: ExportFormat): Uri? =
        createInTree(context, tree, name, format.mimeType)

    private fun createInTree(context: Context, tree: Uri, name: String, mimeType: String): Uri? = runCatching {
        val dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        DocumentsContract.createDocument(context.contentResolver, dir, mimeType, name)
    }.onFailure { Log.w(TAG, "Cannot create $name in $tree", it) }.getOrNull()

    /** Makes a photo saved to Pictures/Photograin visible to galleries. */
    fun finish(context: Context, uri: Uri) {
        if (uri.authority != MediaStore.AUTHORITY || Build.VERSION.SDK_INT < 29) return
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        context.contentResolver.update(uri, values, null, null)
    }

    /** Removes a file whose export failed, so no empty file is left behind. */
    fun discard(context: Context, uri: Uri) {
        runCatching {
            if (uri.authority == MediaStore.AUTHORITY) {
                context.contentResolver.delete(uri, null, null)
            } else {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            }
        }
    }

    /**
     * As [discard] for a file the user picked, which may be one of theirs chosen to be replaced:
     * it is removed only while it is empty, as the system makes a new one.
     */
    fun discardPicked(context: Context, uri: Uri) {
        val size = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()
        if (size == 0L) discard(context, uri)
    }

    /** Whether [uri] is a photo saved to Download/Photograin because Pictures refused its type. */
    fun isInDownloads(uri: Uri): Boolean =
        uri.authority == MediaStore.AUTHORITY && uri.pathSegments.contains("downloads")

    /**
     * Pictures/Photograin through MediaStore, which needs no permission from Android 10 on.
     * The images table only takes types the system can decode, so JPEG XL is refused on most
     * phones; such files go to Download/Photograin, the one shared folder that takes any type.
     */
    @RequiresApi(29)
    private fun inPictures(context: Context, name: String, mimeType: String): Uri? {
        val targets = listOf(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Pictures/$FOLDER_NAME",
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Download/$FOLDER_NAME",
        )
        for ((table, path) in targets) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            runCatching { context.contentResolver.insert(table, values) }
                .onFailure { Log.w(TAG, "Cannot add $name to $table", it) }
                .getOrNull()
                ?.let { return it }
        }
        return null
    }
}
