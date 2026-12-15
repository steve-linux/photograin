// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.panorama

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.steve_linux.photograin.data.ExportDestination
import io.github.steve_linux.photograin.data.ExportFormat
import io.github.steve_linux.photograin.data.ExportWriter
import io.github.steve_linux.photograin.data.FileNaming
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.PanoAligned
import io.github.steve_linux.photograin.data.PanoOutput
import io.github.steve_linux.photograin.data.PanoramaStitcher
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.model.PanoProblem
import io.github.steve_linux.photograin.model.PanoProjection
import io.github.steve_linux.photograin.model.PanoramaPlan
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PanoError { UNREADABLE, NO_OVERLAP, OUT_OF_MEMORY, FAILED, SAVE_FAILED }

data class PanoUiState(
    val uris: List<Uri> = emptyList(),
    val probing: Boolean = false,
    val problem: PanoProblem? = null,
    /** Set once the shots are aligned: how many made it in, and which were left out. */
    val aligned: Boolean = false,
    val usedCount: Int = 0,
    val leftOut: Int = 0,
    val projection: PanoProjection = PanoProjection.SPHERICAL,
    /** Perspective cannot show views past about 150 degrees. */
    val perspectiveFits: Boolean = true,
    val crop: Boolean = true,
    val preview: Bitmap? = null,
    val previewing: Boolean = false,
    /** Full panorama size in megapixels, and whether memory forced it below full size. */
    val megapixels: Float = 0f,
    val reduced: Boolean = false,
    val stage: PanoramaStitcher.Stage? = null,
    val progress: Float = 0f,
    val error: PanoError? = null,
    /** Set when the settings say to ask where to save: the file name to suggest. */
    val askDestination: String? = null,
    /** The saved panorama, to open in the editor. */
    val saved: Uri? = null,
) {
    val running: Boolean get() = stage != null
    val canStitch: Boolean
        get() = aligned && usedCount >= 2 && !running && askDestination == null && error != PanoError.NO_OVERLAP
}

/**
 * Stitches the picked shots into a panorama: aligns them at once, shows a quick preview of the
 * chosen projection, then stitches at full size, saves a high-quality JPEG (with the metadata of
 * the middle shot) next to the other exports and hands it to the editor.
 */
class PanoramaViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsStore.get(app)
    private val prefs = Preferences(app)
    private var aligned: PanoAligned? = null
    private var job: Job? = null
    private var previewJob: Job? = null
    private var pending: PanoOutput? = null

    private val _state = MutableStateFlow(PanoUiState())
    val state: StateFlow<PanoUiState> = _state.asStateFlow()

    fun start(uris: List<Uri>) {
        clear()
        val distinct = uris.distinct()
        _state.value = PanoUiState(uris = distinct, probing = true)
        job = viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            val input = withContext(Dispatchers.IO) {
                runCatching { PanoramaStitcher.probe(app, distinct) }
                    .onFailure { Log.w(TAG, "Cannot read the shots", it) }
                    .getOrNull()
            }
            if (input == null) {
                _state.update { it.copy(probing = false, error = PanoError.UNREADABLE) }
                return@launch
            }
            val problem = PanoramaPlan.problem(input.frames)
            _state.update { it.copy(probing = false, problem = problem) }
            if (problem != null) return@launch

            _state.update { it.copy(stage = PanoramaStitcher.Stage.DECODE, progress = 0f) }
            val result = try {
                PanoramaStitcher.align(app, input) { stage, fraction ->
                    _state.update { it.copy(stage = stage, progress = fraction) }
                    isActive
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(stage = null) }
                throw e
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Out of memory", e)
                _state.update { it.copy(stage = null, error = PanoError.OUT_OF_MEMORY) }
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "Alignment failed", e)
                _state.update { it.copy(stage = null, error = PanoError.FAILED) }
                return@launch
            }
            aligned = result
            val alignment = result.alignment
            if (!alignment.stitchable) {
                _state.update { it.copy(stage = null, aligned = true, error = PanoError.NO_OVERLAP) }
                return@launch
            }
            val layouts = PanoramaStitcher.layouts(result)
            val perspective = layouts[PanoProjection.PERSPECTIVE]
            val projection = PanoramaPlan.autoProjection(layouts, input.frames[0].height)
            _state.update {
                it.copy(
                    stage = null,
                    aligned = true,
                    usedCount = alignment.usedCount,
                    leftOut = alignment.leftOut.size,
                    perspectiveFits = perspective != null && !perspective.tooWide,
                    projection = projection,
                )
            }
            refresh()
        }
    }

    fun setProjection(projection: PanoProjection) {
        if (projection == _state.value.projection || _state.value.running) return
        if (projection == PanoProjection.PERSPECTIVE && !_state.value.perspectiveFits) return
        _state.update { it.copy(projection = projection) }
        refresh()
    }

    fun setCrop(on: Boolean) {
        if (on == _state.value.crop || _state.value.running) return
        _state.update { it.copy(crop = on) }
        refresh()
    }

    /** Redraws the preview and the size for the current options. */
    private fun refresh() {
        val current = aligned ?: return
        previewJob?.cancel()
        _state.update { it.copy(previewing = true) }
        previewJob = viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            val s = _state.value
            val preview = try {
                val plan = PanoramaStitcher.plan(app, current, s.projection, s.crop)
                if (plan != null) {
                    val (layout, scale) = plan
                    _state.update {
                        it.copy(megapixels = layout.pixels * scale * scale / 1_000_000f, reduced = scale < 1f)
                    }
                }
                PanoramaStitcher.preview(current, s.projection, s.crop) { isActive }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "Preview failed", e)
                null
            }
            // Previews are a few megabytes: the screen may still be drawing the old one, so the
            // garbage collector frees them rather than recycle().
            if (!isActive) return@launch
            _state.update { it.copy(preview = preview, previewing = false) }
        }
    }

    fun stitch() {
        val current = aligned ?: return
        if (!_state.value.canStitch) return
        val s = _state.value
        previewJob?.cancel()
        _state.update { it.copy(stage = PanoramaStitcher.Stage.DECODE, progress = 0f, error = null) }
        job = viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            val output = try {
                val (_, scale) = PanoramaStitcher.plan(app, current, s.projection, s.crop)
                    ?: throw IllegalStateException("Nothing to stitch")
                PanoramaStitcher.stitch(app, current, s.projection, s.crop, scale) { stage, fraction ->
                    _state.update { it.copy(stage = stage, progress = fraction) }
                    isActive
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(stage = null) }
                throw e
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Out of memory", e)
                _state.update { it.copy(stage = null, error = PanoError.OUT_OF_MEMORY) }
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "Stitching failed", e)
                _state.update { it.copy(stage = null, error = PanoError.FAILED) }
                return@launch
            }
            val name = PanoramaPlan.fileName(
                ImageLoader.queryName(app, output.reference),
                dated = settings.value.naming == FileNaming.DATE,
            )
            val target = ExportDestination.create(app, settings.value, name, ExportFormat.JPEG)
            if (target == null) {
                pending = output
                _state.update { it.copy(stage = null, askDestination = name) }
            } else {
                save(output, target)
            }
        }
    }

    /** The user picked where to save, or cancelled ([target] null). */
    fun saveTo(target: Uri?) {
        val output = pending ?: return
        pending = null
        _state.update { it.copy(askDestination = null) }
        if (target == null) {
            output.bitmap.recycle()
            return
        }
        viewModelScope.launch(Dispatchers.Default) { save(output, target) }
    }

    private fun save(output: PanoOutput, target: Uri) {
        val app = getApplication<Application>()
        _state.update { it.copy(stage = PanoramaStitcher.Stage.BLEND, progress = 1f) }
        try {
            // Nearly lossless: the panorama is a starting point for editing, not a final export.
            val options = settings.value.export.copy(
                format = ExportFormat.JPEG,
                quality = 97,
                maxLongEdge = null,
                colorProfile = output.profile,
            )
            ExportWriter.write(app, output.bitmap, output.reference, target, options)
            ExportDestination.finish(app, target)
            prefs.addRecent(target)
            _state.update { it.copy(stage = null, saved = target) }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot save the panorama", e)
            ExportDestination.discard(app, target)
            _state.update { it.copy(stage = null, error = PanoError.SAVE_FAILED) }
        } finally {
            output.bitmap.recycle()
        }
    }

    fun cancel() {
        val wasAligning = !_state.value.aligned
        job?.cancel()
        _state.update { it.copy(stage = null) }
        // Without an alignment there is nothing to show: cancelling it closes the screen.
        if (wasAligning) clear()
    }

    fun clear() {
        val running = listOfNotNull(job, previewJob)
        running.forEach { it.cancel() }
        pending?.bitmap?.recycle()
        pending = null
        // Native code may still be reading the small shots: free them once it has stopped.
        aligned?.let { old ->
            viewModelScope.launch {
                running.forEach { it.join() }
                old.release()
            }
        }
        aligned = null
        job = null
        previewJob = null
        _state.value = PanoUiState()
    }

    override fun onCleared() {
        // The small shots are left to the garbage collector: a cancelled job may still be reading them.
        pending?.bitmap?.let(Bitmap::recycle)
    }

    private companion object {
        const val TAG = "PanoramaViewModel"
    }
}
