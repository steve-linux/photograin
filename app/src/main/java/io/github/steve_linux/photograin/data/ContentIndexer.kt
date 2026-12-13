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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Finds what photos show (see [SceneSegmenter.classify]) so they can be searched by content,
 * on the phone and offline, one photo after the other in the background. The results go to
 * the [CatalogStore]; [progress] says how far it got while it runs.
 */
object ContentIndexer {
    data class Progress(val done: Int, val total: Int)

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    // The photos whose analysis failed since the app started, so the Gallery can say so rather
    // than look as if it were still working on them.
    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    fun isAvailable(context: Context) = SceneSegmenter.isInstalled(context)

    /** Analyzes those of [uris] not analyzed yet (all of them when [again]). Does nothing without the masks pack. */
    @Synchronized
    fun analyze(context: Context, uris: List<Uri>, again: Boolean = false) {
        val app = context.applicationContext
        if (!isAvailable(app)) return
        val store = CatalogStore.get(app)
        val wanted = uris.distinct().filter { again || store.value.content(CatalogStore.keyOf(it)) == null }
        if (wanted.isEmpty()) return
        // A new request waits for the one running and adds to it rather than stopping it.
        val previous = job
        job = scope.launch {
            previous?.join()
            val todo = wanted.filter { again || store.value.content(CatalogStore.keyOf(it)) == null }
            todo.forEachIndexed { i, uri ->
                if (!isActive) return@launch
                _progress.value = Progress(i, todo.size)
                val bitmap = thumbnail(app, uri)
                if (bitmap == null) {
                    Log.w("ContentIndexer", "Cannot read $uri")
                    _failed.update { it + uri.toString() }
                    return@forEachIndexed
                }
                try {
                    val tags = SceneSegmenter.classify(app, bitmap)
                    store.update { it.setContent(CatalogStore.keyOf(uri), uri.toString(), tags) }
                    _failed.update { it - uri.toString() }
                } catch (e: SceneSegmenter.MissingPack) {
                    return@launch
                } catch (e: Exception) {
                    Log.w("ContentIndexer", "Cannot analyze $uri", e)
                    _failed.update { it + uri.toString() }
                } finally {
                    bitmap.recycle()
                }
            }
        }.also { it.invokeOnCompletion { finished(it) } }
    }

    @Synchronized
    private fun finished(cause: Throwable?) {
        if (job?.isActive != true) _progress.value = null
    }

    @Synchronized
    fun cancel() {
        job?.cancel()
        job = null
        _progress.value = null
    }

    /** An upright picture of the photo large enough for the scene model. */
    private fun thumbnail(context: Context, uri: Uri): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { context.contentResolver.loadThumbnail(uri, Size(SIZE, SIZE), null) }.getOrNull()?.let { return it }
        }
        return ImageLoader.thumbnail(context, uri, SIZE)
    }

    private const val SIZE = 512
}
