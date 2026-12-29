// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Finds the faces in photos for the People view, on the phone and offline, one photo after the
 * other in the background, and groups them by person (see [io.github.steve_linux.photograin.model.FaceIndex]).
 * Runs only while the People view is on and the faces pack installed; [progress] says how far
 * it got.
 */
object FaceIndexer {
    data class Progress(val done: Int, val total: Int)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun isAvailable(context: Context) = FaceStore.get(context).enabled.value && FaceRecognizer.isInstalled(context)

    /** Analyzes those of [uris] not analyzed yet (all of them when [again]). */
    @Synchronized
    fun analyze(context: Context, uris: List<Uri>, again: Boolean = false) {
        val app = context.applicationContext
        if (!isAvailable(app)) return
        val store = FaceStore.get(app)
        val wanted = uris.distinct().filter { again || !store.value.isScanned(RecipeStore.keyOf(it.toString())) }
        if (wanted.isEmpty()) return
        // A new request waits for the one running and adds to it rather than stopping it.
        val previous = job
        job = scope.launch {
            previous?.join()
            val todo = wanted.filter { again || !store.value.isScanned(RecipeStore.keyOf(it.toString())) }
            try {
                todo.forEachIndexed { i, uri ->
                    if (!isActive || !store.enabled.value) return@launch
                    _progress.value = Progress(i, todo.size)
                    val key = RecipeStore.keyOf(uri.toString())
                    val bitmap = picture(app, uri)
                    if (bitmap == null) {
                        // Unreadable: counted as analyzed, so it is not tried at every visit.
                        store.update(save = false) { if (isActive) it.withPhoto(key, uri.toString(), emptyList()) else it }
                        return@forEachIndexed
                    }
                    try {
                        val found = FaceRecognizer.analyze(app, bitmap)
                        if (!isActive || !store.enabled.value) return@launch
                        // Checked again inside: the user may be deleting every face right now.
                        store.update(save = false) { if (isActive) it.withPhoto(key, uri.toString(), found) else it }
                    } catch (e: FaceRecognizer.MissingPack) {
                        return@launch
                    } catch (e: Exception) {
                        Log.w("FaceIndexer", "Cannot analyze $uri", e)
                    } catch (e: OutOfMemoryError) {
                        Log.w("FaceIndexer", "Out of memory on $uri", e)
                    } finally {
                        bitmap.recycle()
                    }
                    if (i % SAVE_EVERY == SAVE_EVERY - 1) {
                        store.update(save = false) { it.consolidate() }
                        store.save()
                    }
                }
            } finally {
                if (store.enabled.value) {
                    store.update(save = false) { it.consolidate() }
                    store.save()
                }
            }
        }.also { it.invokeOnCompletion { finished() } }
    }

    @Synchronized
    private fun finished() {
        if (job?.isActive != true) _progress.value = null
    }

    @Synchronized
    fun cancel() {
        // Every request, not only the last: those before it would go on otherwise. The last stays
        // in [job], so that a new one still waits for what was running to stop.
        scope.coroutineContext.cancelChildren()
        _progress.value = null
    }

    /**
     * An upright picture of the photo for the models; the People view crops faces out of
     * [FacePictures], which load the same way, so the boxes found here fit them.
     */
    internal fun picture(context: Context, uri: Uri, size: Int = SIZE): Bitmap? {
        val system = if (Build.VERSION.SDK_INT >= 29) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(size, size), null) }.getOrNull()
        } else {
            null
        }
        val bitmap = system ?: ImageLoader.thumbnail(context, uri, size) ?: return null
        if (bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
        // Hardware or other bitmaps cannot be read pixel by pixel.
        return bitmap.copy(Bitmap.Config.ARGB_8888, false).also { bitmap.recycle() }
    }

    /** Large enough to recognize faces a tenth of the photo wide. */
    private const val SIZE = 1024
    private const val SAVE_EVERY = 25
}
