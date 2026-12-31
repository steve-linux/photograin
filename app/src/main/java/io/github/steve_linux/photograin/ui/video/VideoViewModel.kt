// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.video

import android.app.Application
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.steve_linux.photograin.data.LookLibrary
import io.github.steve_linux.photograin.data.LutEntry
import io.github.steve_linux.photograin.data.VideoExporter
import io.github.steve_linux.photograin.data.VideoRecipeStore
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.Look
import io.github.steve_linux.photograin.model.ParamSpec
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.model.VideoEdit
import io.github.steve_linux.photograin.model.VideoTrim
import io.github.steve_linux.photograin.work.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The video tools: the photo groups that work frame by frame, then trimming and sound. */
enum class VideoTool { LOOK, LIGHT, COLOR, DETAIL, EFFECTS, TRIM }

data class VideoUiState(
    val uri: Uri? = null,
    val name: String? = null,
    val durationMs: Long = 0,
    val loading: Boolean = false,
    val edit: VideoEdit = VideoEdit(),
    val tool: VideoTool = VideoTool.LOOK,
    val lut: CubeLut? = null,
    val luts: List<LutEntry> = emptyList(),
    val userPresets: List<Preset> = emptyList(),
    /** 0..1 while exporting. */
    val exportProgress: Float? = null,
    val message: VideoMessage? = null,
    /** Where the last export went, to open or share it. */
    val exported: Uri? = null,
)

enum class VideoMessage { OPEN_FAILED, EXPORTED, EXPORT_FAILED, LUT_INVALID, PRESET_SAVED, PRESET_FAILED }

class VideoViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(VideoUiState())
    val state: StateFlow<VideoUiState> = _state.asStateFlow()

    private val library = LookLibrary(app)
    private val recipes = VideoRecipeStore(app)
    private val exporter = VideoExporter(app)
    private var saveJob: Job? = null
    private var loadJob: Job? = null

    /** Where the export under way will go: it is removed if the export is cancelled. */
    private var target: Uri? = null

    /** The finished file is being copied to its place: the next export has to wait for it. */
    private var publishing = false

    fun open(uri: Uri) {
        if (_state.value.uri == uri) return
        // Another video opened from outside: this one's edit is saved and its export stopped.
        close()
        _state.value = VideoUiState(uri = uri, loading = true)
        loadJob = viewModelScope.launch {
            try {
                val (duration, saved, luts, presets) = withContext(Dispatchers.IO) {
                    val duration = MediaMetadataRetriever().run {
                        try {
                            setDataSource(getApplication(), uri)
                            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        } finally {
                            release()
                        }
                    }
                    Loaded(duration, recipes.load(uri) ?: VideoEdit(), library.luts(), library.userPresets())
                }
                if (duration <= 0) throw IllegalStateException("No duration")
                _state.update {
                    it.copy(
                        loading = false, durationMs = duration, edit = saved, luts = luts, userPresets = presets,
                        name = uri.lastPathSegment,
                    )
                }
                loadLut(saved.adjustments.look)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Cannot open video $uri", e)
                _state.value = VideoUiState(message = VideoMessage.OPEN_FAILED)
            }
        }
    }

    fun close() {
        loadJob?.cancel()
        saveJob?.cancel()
        dropExport()
        // While loading there is no edit yet: saving would replace the stored one with none.
        if (!_state.value.loading) saveNow()
        _state.value = VideoUiState()
    }

    fun selectTool(tool: VideoTool) = _state.update { it.copy(tool = tool) }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    // --- Adjustments ----------------------------------------------------------------------

    fun setParam(spec: ParamSpec, value: Float) = updateEdit { it.copy(adjustments = spec.set(it.adjustments, value)) }

    fun resetParam(spec: ParamSpec) = setParam(spec, spec.default)

    fun resetGroup(group: ToolGroup) = updateEdit { e ->
        var a = e.adjustments
        for (spec in io.github.steve_linux.photograin.model.Params.forGroup(group)) a = spec.set(a, spec.default)
        e.copy(adjustments = a)
    }

    fun resetAll() {
        updateEdit { VideoEdit() }
        _state.update { it.copy(lut = null) }
    }

    fun applyPreset(preset: Preset) {
        updateEdit { it.copy(adjustments = preset.applyTo(it.adjustments)) }
        loadLut(_state.value.edit.adjustments.look)
    }

    fun savePreset(name: String) = changePresets(VideoMessage.PRESET_SAVED) {
        library.savePreset(Preset(id = "", name = name, adjustments = _state.value.edit.adjustments))
    }

    fun deletePreset(preset: Preset) = changePresets { library.deletePreset(preset.id) }
    fun renamePreset(id: String, name: String) = changePresets { library.renamePreset(id, name) }
    fun duplicatePreset(id: String, name: String) = changePresets(VideoMessage.PRESET_SAVED) { library.duplicatePreset(id, name) }

    private fun changePresets(message: VideoMessage? = null, change: () -> Unit) {
        viewModelScope.launch {
            try {
                val presets = withContext(Dispatchers.IO) { change(); library.userPresets() }
                _state.update { it.copy(userPresets = presets, message = message ?: it.message) }
            } catch (e: Exception) {
                Log.w(TAG, "Cannot update presets", e)
                _state.update { it.copy(message = VideoMessage.PRESET_FAILED) }
            }
        }
    }

    fun importLut(uri: Uri) {
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) { library.importLuts(uri) }
                val luts = withContext(Dispatchers.IO) { library.luts() }
                _state.update { it.copy(luts = luts) }
                // A zip adds many tables: the user picks one.
                added.singleOrNull()?.let(::selectLut)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot import LUT $uri", e)
                _state.update { it.copy(message = VideoMessage.LUT_INVALID) }
            }
        }
    }

    fun selectLut(entry: LutEntry?) {
        val look = if (entry == null) Look() else Look(lutId = entry.id, name = entry.name, amount = 1f)
        updateEdit { it.copy(adjustments = it.adjustments.copy(look = look)) }
        loadLut(look)
    }

    fun setLookAmount(amount: Float) = updateEdit { e ->
        e.copy(adjustments = e.adjustments.copy(look = e.adjustments.look.copy(amount = amount.coerceIn(0f, 1f))))
    }

    fun deleteLut(entry: LutEntry) {
        if (_state.value.edit.adjustments.look.lutId == entry.id) selectLut(null)
        viewModelScope.launch {
            val luts = withContext(Dispatchers.IO) {
                library.deleteLut(entry.id)
                library.luts()
            }
            _state.update { it.copy(luts = luts) }
        }
    }

    private fun loadLut(look: Look) {
        val id = look.lutId
        if (id == null) {
            _state.update { it.copy(lut = null) }
            return
        }
        viewModelScope.launch {
            val lut = withContext(Dispatchers.IO) { library.loadLut(id) }
            _state.update { if (it.edit.adjustments.look.lutId == id) it.copy(lut = lut) else it }
        }
    }

    // --- Trim and sound -----------------------------------------------------------------------

    fun setTrim(startMs: Long, endMs: Long) {
        val duration = _state.value.durationMs
        val range = VideoTrim.clamp(startMs, endMs, duration)
        updateEdit { it.copy(startMs = range.first, endMs = range.last.takeIf { end -> end < duration }) }
    }

    fun setRemoveAudio(remove: Boolean) = updateEdit { it.copy(removeAudio = remove) }

    // --- Export ------------------------------------------------------------------------------

    /**
     * Exports to Movies/Photograin, or into [target] (picked by the user before Android 10).
     * Returns false when there is no automatic place and the caller must ask for one.
     */
    fun export(target: Uri? = null): Boolean {
        val s = _state.value
        val uri = s.uri ?: return true
        if (exporter.running || this.target != null || publishing) return true
        val app = getApplication<Application>()
        val destination = target ?: VideoExporter.createInMovies(app, VideoExporter.fileName()) ?: return false
        this.target = destination
        exportWork = Work.begin(app, Work.Kind.VIDEO)
        saveNow()
        _state.update { it.copy(exportProgress = 0f, exported = null) }
        val work = VideoExporter.workFile(app)
        exporter.start(
            source = uri,
            edit = s.edit,
            durationMs = s.durationMs,
            lut = s.lut,
            output = work,
            onProgress = { p ->
                exportWork?.progress(p.coerceIn(0f, 1f))
                _state.update { it.copy(exportProgress = p.coerceIn(0f, 1f)) }
            },
            onDone = { error ->
                if (error != null) {
                    Log.w(TAG, "Video export failed", error)
                    this.target = null
                    endWork()
                    VideoExporter.discard(app, destination)
                    _state.update { it.copy(exportProgress = null, message = VideoMessage.EXPORT_FAILED) }
                } else {
                    publishing = true
                    viewModelScope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            runCatching { VideoExporter.publish(app, work, destination) }
                                .onFailure { Log.w(TAG, "Cannot save the video", it) }.isSuccess
                        }
                        publishing = false
                        endWork()
                        if (this@VideoViewModel.target != destination) {
                            // Cancelled, or the video closed, while it was copied to its place.
                            withContext(Dispatchers.IO) { VideoExporter.discard(app, destination, written = ok) }
                            return@launch
                        }
                        this@VideoViewModel.target = null
                        _state.update {
                            it.copy(
                                exportProgress = null,
                                exported = destination.takeIf { ok },
                                message = if (ok) VideoMessage.EXPORTED else VideoMessage.EXPORT_FAILED,
                            )
                        }
                    }
                }
            },
        )
        return true
    }

    fun cancelExport() {
        dropExport()
        _state.update { it.copy(exportProgress = null) }
    }

    private var exportWork: Work.Task? = null

    private fun endWork() {
        exportWork?.close()
        exportWork = null
    }

    /** Stops the export under way, if any, and removes what it had started. */
    private fun dropExport() {
        val destination = target ?: return
        target = null
        // Not running with a target set: it is being copied to its place, and is removed after that.
        if (!exporter.running) return
        exporter.cancel()
        endWork()
        val app = getApplication<Application>()
        VideoExporter.workFile(app).delete()
        VideoExporter.discard(app, destination)
    }

    // --- Saving ------------------------------------------------------------------------------

    private fun updateEdit(change: (VideoEdit) -> VideoEdit) {
        _state.update { it.copy(edit = change(it.edit)) }
        scheduleSave()
    }

    private fun scheduleSave() {
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            kotlinx.coroutines.delay(SAVE_DELAY_MS)
            saveNow()
        }
    }

    private fun saveNow() {
        val s = _state.value
        val uri = s.uri ?: return
        val edit = s.edit
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { recipes.save(uri, edit) }.onFailure { Log.w(TAG, "Cannot save the video recipe", it) }
        }
    }

    override fun onCleared() {
        dropExport()
        endWork()
    }

    private data class Loaded(val duration: Long, val edit: VideoEdit, val luts: List<LutEntry>, val presets: List<Preset>)

    private companion object {
        const val TAG = "VideoViewModel"
        const val SAVE_DELAY_MS = 600L
    }
}

/** The sliders' group for each tool that has them. */
internal fun VideoTool.group(): ToolGroup? = when (this) {
    VideoTool.LIGHT -> ToolGroup.LIGHT
    VideoTool.COLOR -> ToolGroup.COLOR
    VideoTool.DETAIL -> ToolGroup.DETAIL
    VideoTool.EFFECTS -> ToolGroup.EFFECTS
    else -> null
}

/** Whether [adjustments] change anything in [group]. */
internal fun groupEdited(group: ToolGroup, adjustments: Adjustments): Boolean =
    io.github.steve_linux.photograin.model.Params.forGroup(group).any { it.get(adjustments) != it.default }
