// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.util.Log
import android.util.LruCache
import io.github.steve_linux.photograin.data.Backdrops
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.LookLibrary
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.data.ObjectRemover
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.data.RegionSource
import io.github.steve_linux.photograin.data.LensProfiles
import io.github.steve_linux.photograin.data.SamePhoto
import io.github.steve_linux.photograin.data.SubjectSegmenter
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.render.Exporter
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Renders of recent photos with their saved recipe applied, for the Home comparison.
 * Keyed by the recipe too, so a photo edited again is rendered afresh. Kept on disk as well, up to
 * [DISK_BYTES], since a RAW photo takes seconds to develop.
 */
object EditedThumbnails {
    private const val TAG = "EditedThumbnails"
    // Sized in bytes: the versions screen keeps a few large renders next to the small tiles.
    private val cache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    // One offscreen GL context at a time.
    private val gpu = Mutex()

    /** The edited photo, or null when it has no recipe or cannot be rendered. */
    suspend fun load(context: Context, uri: Uri, size: Int, version: Int = 1): Bitmap? = withContext(Dispatchers.IO) {
        val edit = RecipeStore(context).load(uri, version) ?: return@withContext null
        if (edit == EditState()) return@withContext null
        val key = "$uri\n${edit.toJson().hashCode()}\n$size"
        cache.get(key)?.let { return@withContext it }
        val file = diskFile(context, uri, edit, size)
        gpu.withLock {
            // Rendered while this waited, or on another day.
            cache.get(key)?.let { return@withLock it }
            read(file)?.let { bitmap ->
                cache.put(key, bitmap)
                return@withLock bitmap
            }
            try {
                val base = ImageLoader.baseOrientation(context, uri)
                val library = LookLibrary(context)
                val lut = edit.adjustments.look.lutId?.let { library.loadLut(it) }
                val profileLut = library.profileLut(edit.adjustments.profile)
                val backdrop = Backdrops.forEdit(context, edit, size)
                try {
                    RegionSource.open(context, uri, longEdge = size).use {
                        val subjects = SubjectSegmenter.forEdit(context, it, base, edit)
                        Exporter.render(
                            it, base, edit, lut, size, ColorProfile.SRGB, subjects = subjects, inpaint = ObjectRemover.with(context),
                            lensCorrection = if (edit.correctLens) LensProfiles.read(context, uri) else null,
                            backdrop = backdrop, profileLut = profileLut,
                        ) {}
                    }.also {
                        cache.put(key, it)
                        // Without its LUT, should it come back, the photo is to be rendered again.
                        if (lut != null || edit.adjustments.look.lutId == null) write(context, file, it)
                    }
                } finally {
                    backdrop?.recycle()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot render $uri", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Out of memory on $uri", e)
                null
            }
        }
    }

    /**
     * Where the render of [edit] is kept: named by all that it depends on, so also by the photo's
     * size on disk (it may be replaced), the app's version and the AI packs installed. Not by the
     * address it is read from, and with the size it had when it cannot be read any more: its
     * render is then still found.
     */
    private fun diskFile(context: Context, uri: Uri, edit: EditState, size: Int): File {
        val bytes = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull() ?: SamePhoto.known(context, uri)?.size
        val app = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime }.getOrDefault(0)
        val packs = ModelPacks.installed(context).sorted()
        val name = RecipeStore.keyOf("${RecipeStore.keyOf(uri.toString())}\n$bytes\n$size\n$app\n$packs\n${edit.toJson()}")
        return File(folder(context), "$name.webp")
    }

    private fun folder(context: Context) = File(context.cacheDir, "edited")

    private fun read(file: File): Bitmap? {
        if (!file.isFile) return null
        // Marks it as recently used, so trimming drops others first.
        file.setLastModified(System.currentTimeMillis())
        return BitmapFactory.decodeFile(file.path)
    }

    private fun write(context: Context, file: File, bitmap: Bitmap) {
        runCatching {
            val folder = folder(context).apply { mkdirs() }
            val tmp = File(folder, file.name + ".tmp")
            // WebP keeps what a cut-out leaves transparent.
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            if (!tmp.outputStream().use { bitmap.compress(format, 90, it) } || !tmp.renameTo(file)) tmp.delete()
            var total = 0L
            for (f in folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }) {
                total += f.length()
                if (total > DISK_BYTES) f.delete()
            }
        }.onFailure { Log.w(TAG, "Cannot keep a thumbnail", it) }
    }

    private const val DISK_BYTES = 40L * 1024 * 1024
}
