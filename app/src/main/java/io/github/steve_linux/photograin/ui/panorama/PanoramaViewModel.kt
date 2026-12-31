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
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.PanoProblem
import io.github.steve_linux.photograin.model.PanoProjection
import io.github.steve_linux.photograin.model.PanoramaPlan
import io.github.steve_linux.photograin.work.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class PanoError { UNREADABLE, NO_OVERLAP, OUT_OF_MEMORY, FAILED, SAVE_FAILED, DNG_FAILED }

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
    /** Every shot is RAW, so the panorama can also be saved as a linear DNG. */
    val allRaw: Boolean = false,
    val saveDng: Boolean = false,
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
    /** The same for the DNG, once the JPEG is saved. */
    val askDngDestination: String? = null,
    /** The saved panorama, to open in the editor. */
    val saved: Uri? = null,
) {
    val running: Boolean get() = stage != null
    val canStitch: Boolean
        get() = aligned && usedCount >= 2 && !running && askDestination == null &&
            askDngDestination == null && error != PanoError.NO_OVERLAP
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
    /** A saved JPEG whose DNG waits for the user to pick where to save it. */
    private var pendingDng: Pair<DngJob, Uri>? = null

    /** What the DNG of a saved panorama needs: the same projection, crop and size as the JPEG. */
    private class DngJob(val aligned: PanoAligned, val projection: PanoProjection, val crop: Boolean, val scale: Float)

    private val _state = MutableStateFlow(PanoUiState())
    val state: StateFlow<PanoUiState> = _state.asStateFlow()

    fun start(uris: List<Uri>) {
        clear()
        val distinct = uris.distinct()
        _state.value = PanoUiState(uris = distinct, probing = true)
        val work = Work.begin(getApplication(), Work.Kind.MERGE)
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
            _state.update { it.copy(probing = false, problem = problem, allRaw = input.allRaw) }
            if (problem != null) return@launch

            _state.update { it.copy(stage = PanoramaStitcher.Stage.DECODE, progress = 0f) }
            val result = try {
                PanoramaStitcher.align(app, input) { stage, fraction ->
                    work.progress(fraction)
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
        }.also { it.invokeOnCompletion { work.close() } }
    }

    fun setProjection(projection: PanoProjection) {
        if (projection == _state.value.projection || _state.value.running) return
        if (projection == PanoProjection.PERSPECTIVE && !_state.value.perspectiveFits) return
        _state.update { it.copy(projection = projection) }
        refresh()
    }

    fun setSaveDng(on: Boolean) = _state.update { it.copy(saveDng = on) }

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
        val work = Work.begin(getApplication(), Work.Kind.MERGE)
        job = viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            val output = try {
                val (_, scale) = PanoramaStitcher.plan(app, current, s.projection, s.crop)
                    ?: throw IllegalStateException("Nothing to stitch")
                PanoramaStitcher.stitch(app, current, s.projection, s.crop, scale) { stage, fraction ->
                    work.progress(fraction)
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
            val dng = if (s.saveDng && current.input.allRaw) DngJob(current, s.projection, s.crop, output.scale) else null
            pendingJob = dng
            if (target == null) {
                pending = output
                _state.update { it.copy(stage = null, askDestination = name) }
            } else {
                save(output, target)
            }
        }.also { it.invokeOnCompletion { work.close() } }
    }

    /** The DNG to save after the JPEG of the stitch in progress, if asked for. */
    private var pendingJob: DngJob? = null

    /** The user picked where to save, or cancelled ([target] null). */
    fun saveTo(target: Uri?) {
        val output = pending ?: return
        pending = null
        _state.update { it.copy(askDestination = null) }
        if (target == null) {
            output.bitmap.recycle()
            return
        }
        job = viewModelScope.launch(Dispatchers.Default) { save(output, target) }
    }

    private suspend fun save(output: PanoOutput, target: Uri) {
        val app = getApplication<Application>()
        _state.update { it.copy(stage = PanoramaStitcher.Stage.BLEND, progress = 1f) }
        try {
            // Nearly lossless: the panorama is a starting point for editing, not a final export.
            val options = settings.value.export.copy(
                format = ExportFormat.JPEG,
                quality = 97,
                maxLongEdge = null,
                colorProfile = output.profile,
                // A starting point for editing: no output sharpening or signature yet.
                sharpening = OutputSharpening(),
                signature = null,
            )
            currentCoroutineContext().ensureActive()
            ExportWriter.write(app, output.bitmap, output.reference, target, options)
            // Writing cannot be stopped halfway: if it was cancelled meanwhile, the file goes.
            currentCoroutineContext().ensureActive()
            ExportDestination.finish(app, target)
            prefs.addRecent(target)
        } catch (e: CancellationException) {
            ExportDestination.discard(app, target)
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Cannot save the panorama", e)
            ExportDestination.discard(app, target)
            _state.update { it.copy(stage = null, error = if (e is OutOfMemoryError) PanoError.OUT_OF_MEMORY else PanoError.SAVE_FAILED) }
            return
        } finally {
            output.bitmap.recycle()
        }
        val dngJob = pendingJob
        pendingJob = null
        if (dngJob == null) {
            _state.update { it.copy(stage = null, saved = target) }
            return
        }
        val name = PanoramaPlan.dngName(ImageLoader.queryName(app, target) ?: "photo_Pano.jpg")
        val dng = ExportDestination.create(app, settings.value, name, DNG_MIME)
        if (dng == null) {
            pendingDng = dngJob to target
            _state.update { it.copy(stage = null, askDngDestination = name) }
        } else {
            saveDng(dngJob, target, dng)
        }
    }

    /** The user picked where to save the DNG, or skipped it ([target] null). */
    fun saveDngTo(target: Uri?) {
        val (dngJob, jpeg) = pendingDng ?: return
        pendingDng = null
        _state.update { it.copy(askDngDestination = null) }
        if (target == null) {
            _state.update { it.copy(saved = jpeg) }
            return
        }
        job = viewModelScope.launch(Dispatchers.Default) { saveDng(dngJob, jpeg, target) }
    }

    private suspend fun saveDng(dngJob: DngJob, jpeg: Uri, target: Uri) {
        val app = getApplication<Application>()
        _state.update { it.copy(stage = PanoramaStitcher.Stage.DNG, progress = 0f) }
        try {
            val active = currentCoroutineContext()
            PanoramaStitcher.stitchDng(app, dngJob.aligned, dngJob.projection, dngJob.crop, dngJob.scale, target) { f ->
                _state.update { it.copy(progress = f) }
                active.isActive
            }
            ExportDestination.finish(app, target)
            _state.update { it.copy(stage = null, saved = jpeg) }
        } catch (e: CancellationException) {
            ExportDestination.discard(app, target)
            _state.update { it.copy(stage = null) }
            throw e
        } catch (e: Throwable) {
            // The JPEG is saved already: say the DNG is missing rather than open the editor.
            Log.w(TAG, "Cannot save the panorama DNG", e)
            ExportDestination.discard(app, target)
            _state.update { it.copy(stage = null, error = PanoError.DNG_FAILED) }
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
        pendingDng = null
        pendingJob = null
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
        const val DNG_MIME = "image/x-adobe-dng"
    }
}
