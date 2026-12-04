// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import io.github.steve_linux.photograin.model.VideoEdit
import java.io.File

/** Keeps each video's recipe in app storage, keyed by its URI, as [RecipeStore] does for photos. */
class VideoRecipeStore(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "video-recipes"))

    fun load(uri: Uri): VideoEdit? {
        val file = fileOf(uri)
        if (!file.exists()) return null
        return runCatching { VideoEdit.fromJson(file.readText()) }.getOrNull()
    }

    fun save(uri: Uri, edit: VideoEdit) {
        val file = fileOf(uri)
        if (edit == VideoEdit()) {
            file.delete()
            return
        }
        dir.mkdirs()
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(edit.toJson())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun fileOf(uri: Uri) = File(dir, RecipeStore.keyOf(uri.toString()) + ".json")
}
