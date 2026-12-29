// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.batch

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.steve_linux.photograin.data.AiUpscaler
import io.github.steve_linux.photograin.data.ExportCancelledException
import io.github.steve_linux.photograin.data.ExportDestination
import io.github.steve_linux.photograin.data.Metadata
import io.github.steve_linux.photograin.model.AiDisclosure
import io.github.steve_linux.photograin.model.NameFields
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.ExportWriter
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.LookLibrary
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.data.RegionSource
import io.github.steve_linux.photograin.data.SamePhoto
import io.github.steve_linux.photograin.data.LensProfiles
import io.github.steve_linux.photograin.data.SubjectSegmenter
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.model.CopiedAdjustments
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.render.Exporter
import io.github.steve_linux.photograin.ui.editor.presetLabel
import io.github.steve_linux.photograin.work.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

enum class ItemStatus { PENDING, WORKING, DONE, FAILED }

data class BatchItem(val uri: Uri, val status: ItemStatus = ItemStatus.PENDING)

/** What gets applied to every photo. */
sealed interface BatchSource {
    /** [edit] with the change; masks added without a name are called [label]. */
    fun applyTo(edit: EditState, label: String): EditState

    /** The groups selected when copying in the editor. */
    data class Copied(val settings: CopiedAdjustments) : BatchSource {
        override fun applyTo(edit: EditState, label: String) = edit.copy(adjustments = settings.applyTo(edit.adjustments))
    }

    data class FromPreset(val preset: Preset) : BatchSource {
        override fun applyTo(edit: EditState, label: String) = preset.applyTo(edit, label)
    }
}

data class BatchUiState(
    val items: List<BatchItem> = emptyList(),
    val copied: CopiedAdjustments? = null,
    val userPresets: List<Preset> = emptyList(),
    val source: BatchSource? = null,
    val running: Boolean = false,
    /** Set once a run ends: how many photos succeeded and failed. */
    val result: Pair<Int, Int>? = null,
) {
    val processed get() = items.count { it.status == ItemStatus.DONE || it.status == ItemStatus.FAILED }
}

/**
 * Applies one set of adjustments to many photos. Each photo keeps its own crop and its recipe is
 * saved, so it opens in the editor with the change; optionally every photo is also exported.
 * Photos are processed one at a time to keep memory bounded.
 */
class BatchViewModel(app: Application) : AndroidViewModel(app) {
    private val recipes = RecipeStore(app)
    private val prefs = Preferences(app)
    private val library = LookLibrary(app)
    private val settings = SettingsStore.get(app)
    /** The run on screen; null once it is left, though it may still be stopping (see [last]). */
    @Volatile private var job: Job? = null

    /** The last run started, for the next one to wait for. */
    private var last: Job? = null

    private val _state = MutableStateFlow(BatchUiState())
    val state: StateFlow<BatchUiState> = _state.asStateFlow()

    fun start(uris: List<Uri>) {
        stop()
        job = null
        val copied = prefs.copiedAdjustments
        _state.value = BatchUiState(
            items = uris.distinct().map { BatchItem(it) },
            copied = copied,
            source = copied?.let { BatchSource.Copied(it) },
        )
        viewModelScope.launch {
            val presets = withContext(Dispatchers.IO) { library.userPresets() }
            _state.update { it.copy(userPresets = presets) }
        }
    }

    fun clear() {
        stop()
        job = null
        _state.value = BatchUiState()
    }

    fun selectSource(source: BatchSource) = _state.update { it.copy(source = source) }

    /**
     * Saves the edit to every photo; with [options] also exports each one, into [folder]
     * (a document tree) or, without one, where the settings say.
     */
    fun run(options: ExportOptions?, folder: Uri? = null) {
        val source = _state.value.source ?: return
        if (_state.value.running) return
        _state.update { s -> s.copy(running = true, result = null, items = s.items.map { BatchItem(it.uri) }) }
        val previous = last
        val work = Work.begin(getApplication(), Work.Kind.BATCH)
        job = viewModelScope.launch(Dispatchers.Default) {
            previous?.join()
            AiUpscaler.resetCancel()
            val self = currentCoroutineContext()[Job]
            val total = _state.value.items.size
            var ok = 0
            var failed = 0
            try {
                for ((index, item) in _state.value.items.withIndex()) {
                    ensureActive()
                    setStatus(item.uri, ItemStatus.WORKING)
                    work.progress(index.toFloat() / total)
                    val success = process(item.uri, source, options, folder, index + 1) { p ->
                        // Stopped: the photo under way ends within a tile, not at its last one.
                        ensureActive()
                        work.progress((index + p) / total)
                    }
                    if (success) ok++ else failed++
                    setStatus(item.uri, if (success) ItemStatus.DONE else ItemStatus.FAILED)
                }
            } finally {
                if (job === self) {
                    _state.update { s ->
                        s.copy(
                            running = false, result = ok to failed,
                            // The photo that was being worked on when it was stopped is still to do.
                            items = s.items.map { if (it.status == ItemStatus.WORKING) it.copy(status = ItemStatus.PENDING) else it },
                        )
                    }
                }
            }
        }.also {
            last = it
            it.invokeOnCompletion { work.close() }
        }
    }

    /** Stops the run within a tile of the photo under way; what it was writing is removed. */
    fun stop() {
        val running = job?.takeIf { it.isActive } ?: return
        running.cancel()
        AiUpscaler.cancel()
    }

    private fun setStatus(uri: Uri, status: ItemStatus) = _state.update { s ->
        s.copy(items = s.items.map { if (it.uri == uri) it.copy(status = status) else it })
    }

    /** [onProgress] is called while exporting, and throws CancellationException once the run is stopped. */
    private fun process(
        uri: Uri, source: BatchSource, options: ExportOptions?, folder: Uri?, sequence: Int, onProgress: (Float) -> Unit,
    ): Boolean {
        return try {
            // The edit it may have from another place it was opened from.
            SamePhoto.link(getApplication(), uri, leaveOpen = true)
            val before = recipes.load(uri) ?: EditState()
            // An adaptive preset's masks find the subject, sky... of each photo again on export.
            val label = (source as? BatchSource.FromPreset)?.preset?.let { p ->
                p.builtIn?.let { getApplication<Application>().getString(presetLabel(it)) } ?: p.name
            }.orEmpty()
            val edit = source.applyTo(before, label)
            recipes.save(uri, edit)
            prefs.addRecent(uri)
            if (options != null) export(uri, edit, options, folder, sequence, onProgress)
            true
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "Out of memory on $uri", e)
            false
        } catch (e: CancellationException) {
            throw e
        } catch (e: ExportCancelledException) {
            // Only [stop] cancels the enlargement: this throws, as the run is cancelled.
            onProgress(0f)
            false
        } catch (e: Exception) {
            Log.w(TAG, "Batch failed on $uri", e)
            false
        }
    }

    private fun export(
        uri: Uri, edit: EditState, options: ExportOptions, folder: Uri?, sequence: Int, onProgress: (Float) -> Unit,
    ) {
        val app = getApplication<Application>()
        val base = ImageLoader.baseOrientation(app, uri)
        val lut = edit.adjustments.look.lutId?.let { library.loadLut(it) }
        val profileLut = library.profileLut(edit.adjustments.profile)
        val lens = if (edit.correctLens) LensProfiles.read(app, uri) else null
        RegionSource.open(app, uri).use { original ->
            // Declared in the file when generative AI substantially changed the photo (EU AI Act).
            val aiSource = AiDisclosure.sourceType(edit, original.width, original.height)
            // Each photo has its own subject: a recipe with a subject mask finds it again here.
            val subjects = SubjectSegmenter.forEdit(app, original, base, edit)
            val current = settings.value
            val originalName = ImageLoader.queryName(app, uri)
            val size = Exporter.outputSize(PxSize(original.width, original.height), base, edit, options.maxLongEdge, options.upscale)
            val fields = NameFields(
                originalName,
                taken = Metadata.takenDate(app, uri),
                sequence = sequence,
                title = options.iptc.title,
                width = size.width,
                height = size.height,
            )
            val name = ExportDestination.fileName(originalName, current.naming, options, fields)
            onProgress(0f)
            // Taken names get " (1)" and so on from the provider.
            val target = (if (folder != null) {
                ExportDestination.createInTree(app, folder, name, options.format)
            } else {
                ExportDestination.create(app, current, name, options.format)
            }) ?: throw IOException("Cannot create $name")
            try {
                val (source, render) = Exporter.prepare(app, original, base, edit, options, uri)
                source.use {
                    ExportWriter.renderAndWrite(
                        app, it, base, edit, lut, profileLut, subjects, lens, render, options, uri, target, aiSource, onProgress,
                    )
                }
                ExportDestination.finish(app, target)
            } catch (e: Throwable) {
                // Out of memory too: an empty file must not stay in the gallery.
                ExportDestination.discard(app, target)
                throw e
            }
        }
    }

    private companion object {
        const val TAG = "BatchViewModel"
    }
}
