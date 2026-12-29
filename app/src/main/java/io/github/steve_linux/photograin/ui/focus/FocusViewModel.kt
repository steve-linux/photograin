// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.focus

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
import io.github.steve_linux.photograin.data.FocusOutput
import io.github.steve_linux.photograin.data.FocusStacker
import io.github.steve_linux.photograin.data.HdrInput
import io.github.steve_linux.photograin.data.HdrMerger
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.model.FocusPlan
import io.github.steve_linux.photograin.model.HdrProblem
import io.github.steve_linux.photograin.model.OutputSharpening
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class FocusError { UNREADABLE, OUT_OF_MEMORY, FAILED, SAVE_FAILED }

data class FocusUiState(
    /** In stack order. */
    val uris: List<Uri> = emptyList(),
    val probing: Boolean = false,
    val problem: HdrProblem? = null,
    val megapixels: Float = 0f,
    val reduced: Boolean = false,
    val align: Boolean = true,
    val running: Boolean = false,
    val progress: Float = 0f,
    val error: FocusError? = null,
    /** Set when the settings say to ask where to save: the file name to suggest. */
    val askDestination: String? = null,
    /** The saved merge, to open in the editor. */
    val saved: Uri? = null,
) {
    val canStack: Boolean get() = uris.isNotEmpty() && !probing && problem == null && !running && askDestination == null
}

/**
 * Merges a focus stack into one photo sharp from front to back, saves it as a high-quality
 * JPEG next to the other exports (with the first frame's metadata) and hands it to the editor.
 */
class FocusViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = SettingsStore.get(app)
    private val prefs = Preferences(app)
    private var input: HdrInput? = null
    private var job: Job? = null
    private var pending: FocusOutput? = null

    private val _state = MutableStateFlow(FocusUiState())
    val state: StateFlow<FocusUiState> = _state.asStateFlow()

    fun start(uris: List<Uri>) {
        clear()
        val distinct = uris.distinct()
        _state.value = FocusUiState(uris = distinct, probing = true)
        job = viewModelScope.launch {
            val app = getApplication<Application>()
            val probed = withContext(Dispatchers.IO) {
                runCatching {
                    val order = FocusPlan.order(distinct.map { ImageLoader.queryName(app, it) })
                    HdrMerger.probe(app, order.map { distinct[it] })
                }.onFailure { Log.w(TAG, "Cannot read the stack", it) }.getOrNull()
            }
            if (probed == null) {
                _state.update { it.copy(probing = false, error = FocusError.UNREADABLE) }
                return@launch
            }
            input = probed
            val problem = FocusPlan.problem(probed.frames)
            val scale = if (problem == null) FocusStacker.scaleFor(app, probed.frames) else 1f
            _state.update {
                it.copy(
                    uris = probed.uris,
                    probing = false,
                    problem = problem,
                    megapixels = if (problem == null) FocusPlan.megapixels(probed.frames, scale) else 0f,
                    reduced = scale < 1f,
                )
            }
        }
    }

    fun setAlign(on: Boolean) = _state.update { it.copy(align = on) }

    fun stack() {
        val current = input ?: return
        if (!_state.value.canStack) return
        val align = _state.value.align
        _state.update { it.copy(running = true, progress = 0f, error = null) }
        val work = Work.begin(getApplication(), Work.Kind.MERGE)
        job = viewModelScope.launch(Dispatchers.Default) {
            val app = getApplication<Application>()
            val output = try {
                FocusStacker.stack(app, current, align) { fraction ->
                    work.progress(fraction)
                    _state.update { it.copy(progress = fraction) }
                    isActive
                }
            } catch (e: CancellationException) {
                _state.update { it.copy(running = false) }
                throw e
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "Out of memory", e)
                _state.update { it.copy(running = false, error = FocusError.OUT_OF_MEMORY) }
                return@launch
            } catch (e: Exception) {
                Log.w(TAG, "Focus stacking failed", e)
                _state.update { it.copy(running = false, error = FocusError.FAILED) }
                return@launch
            }
            val name = FocusPlan.fileName(
                ImageLoader.queryName(app, output.reference),
                dated = settings.value.naming == FileNaming.DATE,
            )
            val target = ExportDestination.create(app, settings.value, name, ExportFormat.JPEG)
            if (target == null) {
                pending = output
                _state.update { it.copy(running = false, askDestination = name) }
            } else {
                save(output, target)
            }
        }.also { it.invokeOnCompletion { work.close() } }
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
        job = viewModelScope.launch(Dispatchers.Default) { save(output, target) }
    }

    private suspend fun save(output: FocusOutput, target: Uri) {
        val app = getApplication<Application>()
        _state.update { it.copy(running = true, progress = 1f) }
        try {
            // A starting point for editing: nearly lossless, no output sharpening or signature yet.
            val options = settings.value.export.copy(
                format = ExportFormat.JPEG,
                quality = 97,
                maxLongEdge = null,
                colorProfile = output.profile,
                sharpening = OutputSharpening(),
                signature = null,
            )
            currentCoroutineContext().ensureActive()
            ExportWriter.write(app, output.bitmap, output.reference, target, options)
            // Writing cannot be stopped halfway: if it was cancelled meanwhile, the file goes.
            currentCoroutineContext().ensureActive()
            ExportDestination.finish(app, target)
            prefs.addRecent(target)
            _state.update { it.copy(running = false, saved = target) }
        } catch (e: CancellationException) {
            ExportDestination.discard(app, target)
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Cannot save the focus stack", e)
            ExportDestination.discard(app, target)
            _state.update { it.copy(running = false, error = if (e is OutOfMemoryError) FocusError.OUT_OF_MEMORY else FocusError.SAVE_FAILED) }
        } finally {
            output.bitmap.recycle()
        }
    }

    fun cancel() {
        job?.cancel()
        _state.update { it.copy(running = false) }
    }

    fun clear() {
        job?.cancel()
        pending?.bitmap?.recycle()
        pending = null
        input = null
        _state.value = FocusUiState()
    }

    override fun onCleared() {
        pending?.bitmap?.let(Bitmap::recycle)
    }

    private companion object {
        const val TAG = "FocusViewModel"
    }
}
