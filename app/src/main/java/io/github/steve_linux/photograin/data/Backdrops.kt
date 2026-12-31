// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.net.Uri
import android.util.Log
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.LocalAdjustment
import java.io.File
import java.util.UUID
import kotlin.math.max

/**
 * Photos placed behind a cut-out subject ([Background.IMAGE]). The chosen picture is copied
 * into the app, upright, so the recipe keeps working when the original is moved or deleted
 * and without holding a permission on it; the recipe names the copy by its id.
 */
object Backdrops {
    /** Long edge of the stored copy: sharp enough behind a subject, small enough to keep. */
    const val STORED_LONG_EDGE = 4096

    private fun dir(context: Context) = File(context.filesDir, "backdrops").apply { mkdirs() }

    private fun file(context: Context, id: String): File? =
        id.takeIf { ID.matches(it) }?.let { File(dir(context), "$it.jpg") }

    /** Copies the picture at [uri] into the app and returns its id, or null if it cannot be read. */
    fun import(context: Context, uri: Uri): String? {
        val bitmap = ImageLoader.thumbnail(context, uri, STORED_LONG_EDGE) ?: return null
        val id = UUID.randomUUID().toString()
        val target = file(context, id) ?: return null
        val tmp = File(target.parentFile, target.name + ".tmp")
        val written = runCatching {
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        }.getOrDefault(false)
        bitmap.recycle()
        if (!written || !tmp.renameTo(target)) {
            tmp.delete()
            return null
        }
        return id
    }

    /** The picture [id] in sRGB, at most [maxLongEdge] on its long edge; null if it is gone. */
    fun load(context: Context, id: String, maxLongEdge: Int = STORED_LONG_EDGE): Bitmap? = runCatching {
        val f = file(context, id)?.takeIf { it.isFile } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, bounds)
        val long = max(bounds.outWidth, bounds.outHeight)
        if (long <= 0) return null
        var sample = 1
        while (long / (sample * 2) >= maxLongEdge) sample *= 2
        BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
        })
    }.getOrNull()

    /** The backdrop behind [edit]'s cutout, if it has one, loaded at [maxLongEdge]. */
    fun forEdit(context: Context, edit: EditState, maxLongEdge: Int = STORED_LONG_EDGE): Bitmap? =
        backdropId(edit)?.let { load(context, it, maxLongEdge) }

    /** Id of the picture behind [edit]'s cutout, or null when the cutout has none. */
    fun backdropId(edit: EditState): String? {
        val cutout = edit.masks.getOrNull(LocalAdjustment.cutoutIndex(edit.masks)) ?: return null
        return cutout.backgroundImage?.takeIf { cutout.background == Background.IMAGE }
    }

    /**
     * Deletes the copies that no edit, preset or copied adjustment names any more. Call it when
     * the app starts: later the editor's history may name one that no file does. Those copied in
     * the last day are left, whatever names them.
     */
    fun clean(context: Context, now: Long = System.currentTimeMillis()) {
        runCatching {
            val old = dir(context).listFiles().orEmpty().filter { now - it.lastModified() > DAY_MS }
            if (old.isEmpty()) return
            val used = HashSet<String>()
            // Read as text: also the edits this release cannot read keep their pictures.
            synchronized(RecipeStore.lock) {
                val files = File(context.filesDir, "recipes").listFiles().orEmpty().toList() + File(context.filesDir, "presets.json")
                for (f in files) if (f.isFile) f.useLines { lines -> lines.forEach { used += idsIn(it) } }
            }
            Preferences(context).copiedText?.let { used += idsIn(it) }
            for (f in old) if (f.name.substringBefore('.') !in used) f.delete()
        }.onFailure { Log.w("Backdrops", "Cannot clean up", it) }
    }

    /** Everything in [text] that looks like the id of a backdrop. */
    internal fun idsIn(text: String): Set<String> = ID.findAll(text).mapTo(HashSet()) { it.value }

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    private val ID = Regex("[0-9a-f-]{36}")
}
