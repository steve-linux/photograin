// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.util.Log
import android.util.Size
import io.github.steve_linux.photograin.model.ModelPack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Finds what photos show so they can be searched by content, on the phone and offline, one
 * photo after the other in the background: with the search pack when it is installed (see
 * [ContentEmbedder]), otherwise with the masks pack's scene model (see [SceneSegmenter.classify]),
 * which knows far fewer things and took a dog for a person. The results go to the
 * [CatalogStore]; [progress] says how far it got while it runs.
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

    fun isAvailable(context: Context) = ContentEmbedder.isInstalled(context) || SceneSegmenter.isInstalled(context)

    /**
     * The version of the search pack's vocabulary, which photos analyzed with it carry (see
     * [io.github.steve_linux.photograin.model.Catalog.analyzed]), or null without that pack.
     */
    fun searchVersion(context: Context): Int? = ContentEmbedder.vocabulary(context)?.version

    /**
     * Analyzes those of [uris] not analyzed yet (all of them when [again]). Does nothing
     * without the search or the masks pack.
     */
    @Synchronized
    fun analyze(context: Context, uris: List<Uri>, again: Boolean = false) {
        val app = context.applicationContext
        if (!isAvailable(app)) return
        val store = CatalogStore.get(app)
        val version = searchVersion(app)
        val wanted = uris.distinct().filter { again || !store.value.analyzed(CatalogStore.keyOf(it), version) }
        if (wanted.isEmpty()) return
        // A new request waits for the one running and adds to it rather than stopping it.
        val previous = job
        job = scope.launch {
            previous?.join()
            val todo = wanted.filter { again || !store.value.analyzed(CatalogStore.keyOf(it), version) }
            if (version != null && todo.isNotEmpty() && !ModelPacks.roomFor(app, SEARCH_MEMORY, ModelPack.SEARCH.id)) {
                _failed.update { it + todo.map(Uri::toString) }
                return@launch
            }
            var unsaved = 0
            try {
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
                        val key = CatalogStore.keyOf(uri)
                        if (version != null) {
                            val concepts = ContentEmbedder.concepts(app, bitmap)
                            store.update(save = false) { it.setConcepts(key, uri.toString(), concepts, version) }
                        } else {
                            val tags = SceneSegmenter.classify(app, bitmap)
                            store.update(save = false) { it.setContent(key, uri.toString(), tags) }
                        }
                        _failed.update { it - uri.toString() }
                        // The whole catalog is written each time: now and then is enough.
                        if (++unsaved >= SAVE_EVERY) {
                            store.save()
                            unsaved = 0
                        }
                    } catch (e: SceneSegmenter.MissingPack) {
                        return@launch
                    } catch (e: ContentEmbedder.MissingPack) {
                        return@launch
                    } catch (e: Exception) {
                        Log.w("ContentIndexer", "Cannot analyze $uri", e)
                        _failed.update { it + uri.toString() }
                    } catch (e: OutOfMemoryError) {
                        Log.w("ContentIndexer", "Out of memory on $uri", e)
                        _failed.update { it + uri.toString() }
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                store.save()
            }
        }.also { it.invokeOnCompletion { finished(it) } }
    }

    @Synchronized
    private fun finished(cause: Throwable?) {
        if (job?.isActive != true) {
            _progress.value = null
            // CLIP's weights take some 350 MB: they stay only while photos are being analyzed.
            ContentEmbedder.free()
        }
    }

    @Synchronized
    fun cancel() {
        // Every request, not only the last: those before it would go on otherwise. The last stays
        // in [job], so that a new one still waits for what was running to stop.
        scope.coroutineContext.cancelChildren()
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
    private const val SAVE_EVERY = 25

    /** What the search pack's model takes while it runs, with some margin. */
    private const val SEARCH_MEMORY = 450L shl 20
}
