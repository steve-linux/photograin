// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.app.Application
import androidx.exifinterface.media.ExifInterface
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.steve_linux.photograin.data.ExportCancelledException
import io.github.steve_linux.photograin.data.AiUpscaler
import io.github.steve_linux.photograin.data.AiDenoiseSource
import io.github.steve_linux.photograin.data.AiDenoiser
import io.github.steve_linux.photograin.data.AiStylizer
import io.github.steve_linux.photograin.data.DenoiseBlocks
import io.github.steve_linux.photograin.data.DenoiseCache
import io.github.steve_linux.photograin.data.AiModels
import io.github.steve_linux.photograin.data.Backdrops
import io.github.steve_linux.photograin.data.ExportDestination
import io.github.steve_linux.photograin.data.Metadata
import io.github.steve_linux.photograin.model.AiDisclosure
import io.github.steve_linux.photograin.model.NameFields
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.ExportWriter
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.LoadedImage
import io.github.steve_linux.photograin.data.LookLibrary
import io.github.steve_linux.photograin.data.LutEntry
import io.github.steve_linux.photograin.data.DepthEstimator
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.data.PhotoAnalyzer
import io.github.steve_linux.photograin.data.ObjectRemover
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.data.RecipeVersion
import io.github.steve_linux.photograin.data.RegionSource
import io.github.steve_linux.photograin.data.Retoucher
import io.github.steve_linux.photograin.data.SamePhoto
import io.github.steve_linux.photograin.data.SaveLocation
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.data.ObjectSelector
import io.github.steve_linux.photograin.data.SceneSegmenter
import io.github.steve_linux.photograin.data.SkySelector
import io.github.steve_linux.photograin.data.SubjectSegmenter
import io.github.steve_linux.photograin.data.ReplayVideo
import io.github.steve_linux.photograin.data.VideoExporter
import io.github.steve_linux.photograin.model.EditReplay
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.BaseOrientation
import io.github.steve_linux.photograin.model.DepthMap
import io.github.steve_linux.photograin.model.AdjustmentGroup
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.ArtStyle
import io.github.steve_linux.photograin.model.CopiedAdjustments
import io.github.steve_linux.photograin.model.AspectRatio
import io.github.steve_linux.photograin.model.AutoLight
import io.github.steve_linux.photograin.model.AutoWhiteBalance
import io.github.steve_linux.photograin.model.CropRect
import io.github.steve_linux.photograin.model.CropSamples
import io.github.steve_linux.photograin.model.Blemishes
import io.github.steve_linux.photograin.model.Distractions
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.Curves
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.Frame
import io.github.steve_linux.photograin.model.FrameStyle
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.ShapeItem
import io.github.steve_linux.photograin.model.ShapeType
import io.github.steve_linux.photograin.model.TextItem
import io.github.steve_linux.photograin.model.Geometry
import io.github.steve_linux.photograin.model.GeometryMapper
import io.github.steve_linux.photograin.model.BrushStroke
import io.github.steve_linux.photograin.model.History
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.LocalParamSpec
import io.github.steve_linux.photograin.model.Mask
import io.github.steve_linux.photograin.model.MaskPart
import io.github.steve_linux.photograin.model.MaskOperation
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.SubjectMask
import io.github.steve_linux.photograin.model.Subjects
import io.github.steve_linux.photograin.model.WhiteBalance
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.Mat3
import io.github.steve_linux.photograin.model.WbPreset
import io.github.steve_linux.photograin.model.RawWhiteBalance
import io.github.steve_linux.photograin.model.RawAutoWhiteBalance
import io.github.steve_linux.photograin.model.Profile
import io.github.steve_linux.photograin.model.Profiles
import io.github.steve_linux.photograin.model.RangeType
import io.github.steve_linux.photograin.model.MaskRange
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.MonochromeMix
import io.github.steve_linux.photograin.model.Calibration
import io.github.steve_linux.photograin.model.ColorGrade
import io.github.steve_linux.photograin.model.Defringe
import io.github.steve_linux.photograin.model.Hsl
import io.github.steve_linux.photograin.model.HslBand
import io.github.steve_linux.photograin.model.Look
import io.github.steve_linux.photograin.model.PanelReset
import io.github.steve_linux.photograin.model.ParamSpec
import io.github.steve_linux.photograin.model.PointColor
import io.github.steve_linux.photograin.model.Placement
import io.github.steve_linux.photograin.model.PhotoTraits
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PresetAdvisor
import io.github.steve_linux.photograin.model.Advice
import io.github.steve_linux.photograin.model.AdviceKind
import io.github.steve_linux.photograin.model.EditAdvisor
import io.github.steve_linux.photograin.model.PhotoFacts
import io.github.steve_linux.photograin.model.PointList
import io.github.steve_linux.photograin.work.Work
import io.github.steve_linux.photograin.model.Suggestion
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.model.Removal
import io.github.steve_linux.photograin.model.Retouch
import io.github.steve_linux.photograin.model.SceneRegion
import io.github.steve_linux.photograin.model.RetouchSpot
import io.github.steve_linux.photograin.model.RetouchType
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.model.flippedHorizontally
import io.github.steve_linux.photograin.model.lensCorrection
import io.github.steve_linux.photograin.model.flippedVertically
import io.github.steve_linux.photograin.model.rotatedClockwise
import io.github.steve_linux.photograin.model.Quad
import io.github.steve_linux.photograin.model.Guide
import io.github.steve_linux.photograin.model.GuidedUpright
import io.github.steve_linux.photograin.math.Horizon
import io.github.steve_linux.photograin.math.LineSegment
import io.github.steve_linux.photograin.math.LineSegments
import io.github.steve_linux.photograin.model.Upright
import io.github.steve_linux.photograin.model.UprightMode
import io.github.steve_linux.photograin.render.Exporter
import io.github.steve_linux.photograin.render.ShaderParams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.abs
import kotlin.math.roundToInt

enum class Message {
    EXPORTED, EXPORTED_TO_PICTURES, EXPORTED_TO_DOWNLOADS, EXPORT_FAILED, LOAD_FAILED, ADJUSTMENTS_COPIED, ADJUSTMENTS_PASTED, OUT_OF_MEMORY,
    LUT_IMPORTED, LUT_PACK_IMPORTED, LUT_INVALID, LUT_MISSING, PROFILE_IMPORTED, PROFILE_INVALID, PRESET_SAVED, PRESET_FAILED, RECIPE_UNREADABLE, HORIZON_NOT_FOUND, GUIDES_UNUSABLE, SUBJECT_FAILED, SKY_NOT_FOUND, SKY_FAILED,
    REGION_NOT_FOUND, REGION_FAILED, MASKS_PACK_MISSING, MASKS_FULL, PRESET_MASK_ADDED, DEPTH_PACK_MISSING, DEPTH_FAILED,
    REMOVE_FAILED, PEOPLE_NOT_FOUND, DUST_NOT_FOUND, SKIN_NOT_FOUND, BLEMISHES_NOT_FOUND, FRINGE_NOT_FOUND, DISTRACTIONS_FAILED, DENOISE_FAILED, DENOISE_MEMORY, STYLE_FAILED, STYLE_MEMORY, AUTO_LIGHT_UNAVAILABLE, HSL_COLOR_NOT_FOUND, AUTO_WB_UNAVAILABLE, BACKDROP_FAILED,
    UPRIGHT_NOT_FOUND, UPRIGHT_TOO_STRONG, UPRIGHT_ALREADY_STRAIGHT,
    XMP_IMPORTED, XMP_IMPORTED_PARTIAL, XMP_INVALID,
    REPLAY_SAVED, REPLAY_NOTHING, REPLAY_FAILED,
    EXPORT_CANCELLED,
}

/** The kinds of distraction found by themselves for removal. */
enum class Distraction { PEOPLE, DUST, BLEMISHES }

/** What gestures on the photo move after a cut-out. */
enum class PlaceTarget { SUBJECT, BACKGROUND }

data class LockedPhoto(val uri: Uri, val version: Int, val action: QuickAction?)

data class EditorUiState(
    val image: LoadedImage? = null,
    val loading: Boolean = false,
    /** The live edit, including a slider that is still being dragged. */
    val edit: EditState = EditState(),
    val autoAdjusting: Boolean = false,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val historyStates: List<EditState> = listOf(EditState()),
    val historyPosition: Int = 0,
    /** Styles first: the quickest way to a good result, and where presets are saved. */
    val tool: ToolGroup = ToolGroup.LOOK,
    /** Press-and-hold on the photo shows the original. */
    val showOriginal: Boolean = false,
    /** Position of the before/after divider (0..1), or null when split view is off. */
    val split: Float? = null,
    val exportProgress: Float? = null,
    /** The user asked to stop the export under way; it ends at the next tile. */
    val exportCancelling: Boolean = false,
    /** Set when the settings name no place to save: the screen asks the user for one. */
    val askDestination: SaveRequest? = null,
    /** The video of the edit needs a place picked by the user (before Android 10); the file name to suggest. */
    val askReplayDestination: String? = null,
    val message: Message? = null,
    /** The photo that was to be opened and that the app may not read any more: the home screen asks for it again. */
    val locked: LockedPhoto? = null,
    /** Chosen on the home screen before the photo: the screen starts it once the photo is open. */
    val pendingAction: QuickAction? = null,
    val hasCopiedAdjustments: Boolean = false,
    /** The parsed table for the edit's look, or null when there is none or it is missing. */
    val lut: CubeLut? = null,
    /** The table of an imported profile ([Adjustments.profile]), once loaded. */
    val profileLut: CubeLut? = null,
    /** The picture behind the cutout, when its background is a photo (see Backdrops). */
    val backdrop: Bitmap? = null,
    /** A picture for the background is being copied into the app. */
    val importingBackdrop: Boolean = false,
    /** What one- and two-finger gestures on the photo move, instead of zooming the view. */
    val placing: PlaceTarget? = null,
    val luts: List<LutEntry> = emptyList(),
    val userPresets: List<Preset> = emptyList(),
    /** Presets recommended for this photo, once it has been looked at; see [PresetAdvisor]. */
    val suggestions: List<Suggestion>? = null,
    /** The photo is being looked at for the recommendations. */
    val analyzing: Boolean = false,
    /** The assistant's panel is open: the photo is looked at for its advice too. */
    val assistantOpen: Boolean = false,
    /** What the assistant knows about the photo, once looked at; see [EditAdvisor]. */
    val facts: PhotoFacts? = null,
    /** Advice the user set aside for this photo. */
    val dismissedAdvice: Set<AdviceKind> = emptySet(),
    /** The AI masks pack is installed: people and landscape masks work. */
    val masksPack: Boolean = false,
    /** The depth pack is installed: depth masks and the lens blur by depth work. */
    val depthPack: Boolean = false,
    /** The local adjustment being edited, by index in [EditState.masks]. */
    val selectedMask: Int? = null,
    val selectedMaskPart: Int = 0,
    /** Tint the selected mask red, to see where it applies. */
    val showMask: Boolean = false,
    /** A mask handle is being dragged: the mask is shown while it moves. */
    val maskDragging: Boolean = false,
    val brush: BrushSettings = BrushSettings(),
    /** The lasso being traced on the selected brush mask, as x, y pairs; filled when the finger lifts. */
    val lassoDraft: List<Float>? = null,
    /** The preview with the healing and clone spots drawn in, or null when there are none. */
    val retouchedPreview: Bitmap? = null,
    /** The AI noise reduction's pack is installed and the model can run. */
    val denoiseAvailable: Boolean = false,
    /** The preview with all its noise removed by the AI, kept while the strength changes. */
    val denoised: DenoisedPreview? = null,
    /** The preview with the AI noise reduction at the edit's strength, or null when it is off. */
    val denoisedPreview: Bitmap? = null,
    /** How far the AI noise reduction of the preview is (0..1), or null when it is not running. */
    val denoiseProgress: Float? = null,
    /** The styles pack is installed: the AI styles can run. */
    val stylesPack: Boolean = false,
    /** The faces pack is installed: the cartoon styles draw the faces with their own model. */
    val facesPack: Boolean = false,
    /** The artistic style worked out on the preview, kept while its strength changes. */
    val styled: StyledPreview? = null,
    /** The preview in the edit's artistic style, or null when it has none. */
    val styledPreview: Bitmap? = null,
    /** How far the artistic style of the preview is (0..1), or null when it is not being worked out. */
    val styleProgress: Float? = null,
    /** What the subject masks cover: the photo's subject and the objects tapped, found once needed. */
    val subjects: Subjects = Subjects(),
    /** The segmentation model is looking for the subject. */
    val findingSubject: Boolean = false,
    val findingSky: Boolean = false,
    /** The models of the masks pack are looking for the parts of people or landscape. */
    val findingRegions: Boolean = false,
    /** The depth model is estimating how far each part of the photo is. */
    val findingDepth: Boolean = false,
    /** The selection model is looking for an object tapped. */
    val selectingObject: Boolean = false,
    /** In the Retouch tab: false for masks, true for healing and clone. */
    val retouchMode: Boolean = false,
    /** The spot being edited, by index in [EditState.retouch]. */
    val selectedSpot: Int? = null,
    /** Type and size (0..1, relative to the screen) of the next spot. */
    val spotType: RetouchType = RetouchType.HEAL,
    val spotSize: Float = 0.3f,
    /** The removal stroke being painted, shown until the finger lifts and it becomes a spot. */
    val removeDraft: BrushStroke? = null,
    /** The inpainting model is filling a removal spot. */
    val removing: Boolean = false,
    /** People or dust are being looked for, to remove them; null when not. */
    val findingDistractions: Distraction? = null,
    /** Shows the photo's fine detail in black and white so that dust stands out ("Visualize spots"). */
    val showSpots: Boolean = false,
    /** How faint the dust that the spot view shows and the dust finder finds may be, 0..1. */
    val spotSensitivity: Float = 0.5f,
    /** The spot view of the retouched preview, once computed. */
    val spotView: Bitmap? = null,
    /**
     * In the Effects tab: 0 effects, 1 frame, 2 text, 3 shapes, 4 vignette, 5 grain, 6 glow,
     * 7 halation, 8 motion and zoom blur, 9 light rays, 10 fog, 11 added light.
     */
    val effectsMode: Int = 0,
    /** The text being edited, by index in [EditState.texts]. */
    val selectedText: Int? = null,
    /** The shape being edited, by index in [EditState.shapes]. */
    val selectedShape: Int? = null,
    /** A tap on the photo picks a color for this, instead of its usual meaning. */
    val picker: Picker = Picker.NONE,
    val hslBand: HslBand = HslBand.RED,
    /** The point color being edited, by index in [Adjustments.pointColors]. */
    val selectedPointColor: Int? = null,
    /** Shows what the selected point color reaches, with the rest of the photo in gray. */
    val showPointRange: Boolean = false,
    /** The four perspective points being placed, shown on the uncorrected photo; null when not placing them. */
    val quadDraft: Quad? = null,
    /** The Guided Upright lines being drawn, on the uncorrected photo; null when not drawing them. */
    val guidesDraft: List<Guide>? = null,
    /** The version of the photo being edited, by id; see [RecipeStore.versions]. */
    val version: Int = 1,
    val versions: List<RecipeVersion> = listOf(RecipeVersion(1)),
) {
    /**
     * The photo the other edits start from: the preview, with the AI noise reduction and the
     * artistic style when they are on.
     */
    val basePreview: Bitmap? get() = styledPreview ?: denoisedPreview ?: image?.preview

    /** [selectedShape] if it still exists. */
    val activeShape: Int? get() = selectedShape?.takeIf { it in edit.shapes.indices }

    /** [selectedText] if it still exists. */
    val activeText: Int? get() = selectedText?.takeIf { it in edit.texts.indices }

    /** [selectedSpot] if it still exists. */
    val activeSpot: Int? get() = selectedSpot?.takeIf { it in edit.retouch.indices }

    val activeMaskPart: Int get() = selectedMaskPart.takeIf { it in 0..(activeMask?.let { i -> edit.masks[i].mask.parts.size } ?: 0) } ?: 0
    /** Editing handles see one component; rendering always sees the complete edit. */
    val editingMasks: List<LocalAdjustment> get() = edit.masks.mapIndexed { i, local ->
        local.copy(mask = local.mask.selection(if (i == activeMask) activeMaskPart else 0))
    }

    /** [selectedPointColor] if it still exists (undo can remove it). */
    val activePointColor: Int? get() = selectedPointColor?.takeIf { it in edit.adjustments.pointColors.indices }

    /** [selectedMask] if it still exists (undo can remove it). */
    val activeMask: Int? get() = selectedMask?.takeIf { it in edit.masks.indices }
}

/** [full] is [of], a preview, with all of its noise removed by the AI. */
class DenoisedPreview(val of: Bitmap, val full: Bitmap)

/**
 * The artistic style [key] worked out on the preview [of], as the maps that carry it over the
 * preview; [faces] is whether the faces pack was there, which changes the cartoons' faces.
 */
class StyledPreview(val of: Bitmap, val key: StyleKey, val maps: AiStylizer.Maps, val faces: Boolean = false)

/**
 * What the maps of an artistic style depend on: the style, for the filters their sliders, for the
 * style of a picture its code.
 */
data class StyleKey(val style: ArtStyle, val a: Float, val b: Float, val code: String = "") {
    companion object {
        fun of(a: Adjustments): StyleKey? {
            val style = ArtStyle.of(a) ?: return null
            return when {
                style.hasOptions -> StyleKey(style, a.artStyleA, a.artStyleB)
                style == ArtStyle.FROM_IMAGE -> StyleKey(style, 0f, 0f, a.artStyleCode)
                else -> StyleKey(style, 0f, 0f)
            }
        }
    }
}

/**
 * The brush used to paint masks. [size] (0..1) sets the radius relative to the screen, so
 * zooming in paints finer detail; [hardness] (0..1) is the part painted at full strength.
 */
data class BrushSettings(
    val size: Float = 0.35f,
    val hardness: Float = 0.4f,
    val erase: Boolean = false,
    /** Trace an outline that is filled when the finger lifts, instead of painting. */
    val lasso: Boolean = false,
)

/** What a tap on the photo picks a color for. */
enum class Picker { NONE, MASK_COLOR, WHITE_BALANCE, HSL, POINT_COLOR, DEFRINGE }

/** An export waiting for the user to pick where it goes. */
data class SaveRequest(val options: ExportOptions, val fileName: String)

class EditorViewModel(app: Application) : AndroidViewModel(app) {
    private val recipes = RecipeStore(app)
    private val prefs = Preferences(app)
    private val library = LookLibrary(app)
    private val settings = SettingsStore.get(app)
    private var history = History(EditState())
    private var loadJob: Job? = null
    private var autoAdjustJob: Job? = null

    /** The previews the main subject and the objects of [EditorUiState.subjects] were found in. */
    private var subjectFor: Bitmap? = null
    private var skyFor: Bitmap? = null
    private var regionsFor: Bitmap? = null
    private var depthFor: Bitmap? = null
    private var objectsFor: Bitmap? = null
    private var suggestionsFor: Bitmap? = null

    /** Recipe writes run one at a time, in order. */
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val _state = MutableStateFlow(EditorUiState(hasCopiedAdjustments = prefs.copiedAdjustments != null))
    val state: StateFlow<EditorUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val luts = withContext(Dispatchers.IO) { library.luts() }
            val presets = withContext(Dispatchers.IO) { library.userPresets() }
            _state.update { it.copy(luts = luts, userPresets = presets) }
        }
        watchDenoise()
        watchStyle()
        watchRetouch()
        watchSpotView()
        watchSubject()
        watchSky()
        watchRegions()
        watchDepth()
        watchObjects()
        watchSuggestions()
        // Load the LUT whenever the edit points at a different one (open, undo, paste, preset).
        viewModelScope.launch {
            _state.map { it.edit.adjustments.look.lutId }.distinctUntilChanged().collectLatest { id ->
                val lut = id?.let { withContext(Dispatchers.IO) { library.loadLut(it) } }
                _state.update { it.copy(lut = lut) }
                if (id != null && lut == null) _state.update { it.copy(message = Message.LUT_MISSING) }
            }
        }
        // Likewise an imported profile's table.
        viewModelScope.launch {
            _state.map { it.edit.adjustments.profile.lutId }.distinctUntilChanged().collectLatest { id ->
                val lut = id?.let { withContext(Dispatchers.IO) { library.loadLut(it) } }
                _state.update { it.copy(profileLut = lut) }
                if (id != null && lut == null) _state.update { it.copy(message = Message.LUT_MISSING) }
            }
        }
        // Likewise the picture behind the cutout. Old bitmaps are left to the collector, since
        // the preview may still be drawing them.
        viewModelScope.launch {
            _state.map { Backdrops.backdropId(it.edit) }.distinctUntilChanged().collectLatest { id ->
                val bitmap = id?.let {
                    withContext(Dispatchers.IO) { Backdrops.load(getApplication(), it, ImageLoader.PREVIEW_LONG_EDGE) }
                }
                _state.update { it.copy(backdrop = bitmap) }
            }
        }
    }

    fun open(uri: Uri, version: Int = 1, action: QuickAction? = null) {
        val current = _state.value
        if (current.image?.uri == uri) {
            if (current.version != version) switchVersion(version)
            if (action != null) _state.update { it.copy(pendingAction = action) }
            return
        }
        autoAdjustJob?.cancel()
        loadJob?.cancel()
        _state.update {
            EditorUiState(loading = true, hasCopiedAdjustments = it.hasCopiedAdjustments, luts = it.luts, userPresets = it.userPresets,
                denoiseAvailable = it.denoiseAvailable, masksPack = it.masksPack, depthPack = it.depthPack,
                stylesPack = it.stylesPack, facesPack = it.facesPack)
        }
        // From here on the sync leaves this photo's edit alone.
        RecipeStore.openPhoto = uri.toString()
        loadJob = viewModelScope.launch {
            try {
                val image = withContext(Dispatchers.IO) { ImageLoader.load(getApplication(), uri) }
                val (versions, saved) = withContext(saveDispatcher) {
                    // Opened before from somewhere else, the photo has the edit made there.
                    val wanted = SamePhoto.link(getApplication(), uri, version)
                    val versions = recipes.versions(uri)
                    val id = wanted.takeIf { v -> versions.any { it.id == v } } ?: 1
                    versions to (id to (recipes.load(uri, id) ?: EditState()))
                }
                val unreadable = withContext(saveDispatcher) { recipes.isUnreadable(uri, saved.first) }
                withContext(saveDispatcher) { prefs.addRecent(uri) }
                history = History(saved.second)
                _state.update {
                    it.copy(image = image, loading = false, edit = saved.second, version = saved.first, versions = versions, pendingAction = action,
                        message = if (unreadable) Message.RECIPE_UNREADABLE else it.message).withHistory()
                }
            } catch (e: CancellationException) {
                // Another photo was opened meanwhile, or this one closed: nothing failed.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Cannot open $uri", e)
                // Its edit is still here, and the photo may well be too: it stays in the list.
                if (withContext(Dispatchers.IO) { SamePhoto.refused(getApplication(), uri) }) {
                    _state.update { it.copy(loading = false, locked = LockedPhoto(uri, version, action)) }
                    return@launch
                }
                prefs.removeRecent(uri)
                _state.update { it.copy(loading = false, message = Message.LOAD_FAILED) }
            } catch (e: OutOfMemoryError) {
                _state.update { it.copy(loading = false, message = Message.OUT_OF_MEMORY) }
            }
        }
    }

    // --- Versions ----------------------------------------------------------------------------

    /** Opens another version of the same photo; the current one is already saved. */
    fun switchVersion(id: Int) {
        val uri = _state.value.image?.uri ?: return
        viewModelScope.launch {
            val edit = withContext(saveDispatcher) { recipes.load(uri, id) } ?: EditState()
            if (_state.value.image?.uri != uri) return@launch
            history = History(edit)
            _state.update { it.copy(edit = edit, version = id, selectedMask = null, selectedSpot = null, selectedText = null, selectedShape = null).withHistory() }
        }
    }

    /** Adds a version starting from the current edit ([copy]) or from the untouched photo, and opens it. */
    fun newVersion(copy: Boolean) {
        val uri = _state.value.image?.uri ?: return
        val start = if (copy) _state.value.edit else EditState()
        viewModelScope.launch {
            val (id, versions) = withContext(saveDispatcher) { recipes.create(uri, start).let { it to recipes.versions(uri) } }
            if (_state.value.image?.uri != uri) return@launch
            history = History(start)
            _state.update { it.copy(edit = start, version = id, versions = versions).withHistory() }
        }
    }

    /** Deletes the current version and opens the first that is left. */
    fun deleteVersion() {
        val uri = _state.value.image?.uri ?: return
        val id = _state.value.version
        viewModelScope.launch {
            val (versions, edit) = withContext(saveDispatcher) {
                recipes.delete(uri, id).let { it to (recipes.load(uri, 1) ?: EditState()) }
            }
            if (_state.value.image?.uri != uri) return@launch
            history = History(edit)
            _state.update { it.copy(edit = edit, version = 1, versions = versions).withHistory() }
        }
    }

    fun renameVersion(name: String) {
        val uri = _state.value.image?.uri ?: return
        val id = _state.value.version
        viewModelScope.launch {
            val versions = withContext(saveDispatcher) { recipes.rename(uri, id, name); recipes.versions(uri) }
            _state.update { if (it.image?.uri == uri) it.copy(versions = versions) else it }
        }
    }

    fun forgetLocked() = _state.update { it.copy(locked = null) }

    fun close() {
        autoAdjustJob?.cancel()
        loadJob?.cancel()
        _state.update {
            EditorUiState(hasCopiedAdjustments = it.hasCopiedAdjustments, luts = it.luts, userPresets = it.userPresets,
                denoiseAvailable = it.denoiseAvailable, masksPack = it.masksPack, depthPack = it.depthPack,
                stylesPack = it.stylesPack, facesPack = it.facesPack)
        }
        // These kept the closed photo's preview alive until the next photo was analyzed.
        subjectFor = null
        skyFor = null
        regionsFor = null
        depthFor = null
        objectsFor = null
        suggestionsFor = null
        viewModelScope.launch(saveDispatcher) {
            // After the last write of the closed photo, unless another is open by now.
            if (_state.value.image == null && !_state.value.loading) RecipeStore.openPhoto = null
        }
        // The models used on this photo take hundreds of megabytes; the next photo loads what it needs.
        viewModelScope.launch(Dispatchers.Default) { AiModels.free() }
    }

    fun pendingActionStarted() = _state.update { it.copy(pendingAction = null) }

    /** The editor side of a [QuickAction]; [QuickAction.ENHANCE] is the export dialog's, so the screen's. */
    fun quickAction(action: QuickAction) {
        when (action) {
            QuickAction.REMOVE_BACKGROUND -> {
                // A second tap shows the cut-out already made rather than stacking another one.
                val existing = _state.value.edit.masks.indexOfFirst {
                    it.mask.type == MaskType.SUBJECT && it.background != Background.KEEP
                }
                if (existing < 0) removeBackground()
                else _state.update { it.copy(selectedMask = existing, tool = ToolGroup.LOCAL, retouchMode = false, picker = Picker.NONE) }
            }
            QuickAction.BLUR_BACKGROUND -> {
                val existing = _state.value.edit.masks.indexOfFirst { it.isBackgroundBlur }
                if (existing < 0) blurBackground()
                else _state.update { it.copy(selectedMask = existing, tool = ToolGroup.LOCAL, retouchMode = false, picker = Picker.NONE) }
            }
            QuickAction.LENS_BLUR -> {
                val existing = _state.value.edit.masks.indexOfFirst { it.isDepthBlur }
                if (existing < 0) blurByDepth()
                else _state.update { it.copy(selectedMask = existing, tool = ToolGroup.LOCAL, retouchMode = false, picker = Picker.NONE) }
            }
            QuickAction.REMOVE_OBJECT -> {
                _state.update {
                    it.copy(tool = ToolGroup.LOCAL, retouchMode = true, picker = Picker.NONE, quadDraft = null, guidesDraft = null)
                }
                setSpotType(RetouchType.REMOVE)
            }
            QuickAction.ENHANCE -> Unit
        }
    }

    fun selectTool(tool: ToolGroup) = _state.update { it.copy(tool = tool, picker = Picker.NONE, quadDraft = null, guidesDraft = null, showPointRange = false) }

    // --- Eyedropper ----------------------------------------------------------------------------

    fun setPicker(picker: Picker) = _state.update { it.copy(picker = picker) }

    fun selectHslBand(band: HslBand) = _state.update { it.copy(hslBand = band) }

    internal fun pickHslBand(x: Float, y: Float): HslBand? {
        val s = _state.value
        if (s.picker != Picker.HSL) return null
        val bitmap = s.image?.preview ?: return null
        val (r, g, b) = averageColor(bitmap, x, y)
        val band = HslBand.fromColor(r, g, b)
        if (band == null) {
            _state.update { it.copy(message = Message.HSL_COLOR_NOT_FOUND) }
        } else {
            selectHslBand(band)
        }
        return band
    }

    internal fun finishHslDrag(image: LoadedImage, version: Int) {
        val current = _state.value
        if (current.image === image && current.version == version) commit()
    }

    /**
     * Uses the color at source-normalized ([x], [y]) for the current [Picker]: the hue of the
     * selected mask's color range, or the white balance that makes it gray.
     */
    fun pickAt(x: Float, y: Float) {
        val s = _state.value
        val bitmap = s.image?.preview ?: return
        if (s.picker == Picker.DEFRINGE) {
            pickFringe(bitmap, x, y)
            return
        }
        val (r, g, b) = averageColor(bitmap, x, y)
        when (s.picker) {
            Picker.NONE, Picker.HSL, Picker.DEFRINGE -> return
            Picker.MASK_COLOR -> {
                val range = s.activeMask?.let { s.edit.masks[it].mask.range } ?: return
                updateMask { it.copy(mask = it.mask.copy(range = range.copy(type = RangeType.COLOR, hue = MaskRange.hueOf(r, g, b), saturation = MaskRange.saturationOf(r, g, b)))) }
            }
            Picker.WHITE_BALANCE -> {
                val raw = s.image?.rawColor
                if (raw != null) {
                    // A RAW file is balanced on its sensor data, as the camera would have done.
                    val linear = floatArrayOf(r, g, b).map { ColorProfile.SRGB.decode(it.toDouble()) }.toDoubleArray()
                    val working = Mat3.apply(ColorProfile.SRGB.conversionTo(s.image?.profile ?: ColorProfile.SRGB), linear)
                    val multipliers = raw.neutralizing(working) ?: return
                    val wb = raw.whiteBalanceFor(multipliers, WbPreset.CUSTOM)
                    updateLive { e -> e.copy(adjustments = e.adjustments.copy(rawWhiteBalance = wb, temperature = 0f, tint = 0f)) }
                    _state.update { it.copy(picker = Picker.NONE) }
                    commit()
                    return
                }
                val (temperature, tint) = WhiteBalance.neutralize(r, g, b) ?: return
                updateLive { e -> e.copy(adjustments = e.adjustments.copy(temperature = temperature, tint = tint)) }
            }
            Picker.POINT_COLOR -> {
                val point = PointColor.sample(r, g, b)
                if (point == null) {
                    _state.update { it.copy(message = Message.HSL_COLOR_NOT_FOUND) }
                    return
                }
                if (s.edit.adjustments.pointColors.size >= PointColor.MAX) return
                updateLive { e -> e.copy(adjustments = e.adjustments.copy(pointColors = e.adjustments.pointColors + point)) }
                _state.update { it.copy(selectedPointColor = it.edit.adjustments.pointColors.lastIndex) }
            }
        }
        _state.update { it.copy(picker = Picker.NONE) }
        commit()
    }

    /**
     * The fringe eyedropper: the purple or green of the most colorful pixels around ([x], [y])
     * sets that color's hue range. The eyedropper stays on, so fringes of the other color can be
     * picked right after.
     */
    private fun pickFringe(bitmap: Bitmap, x: Float, y: Float) {
        val cx = (x * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val cy = (y * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        // A fingertip: the fringe is a thin line inside it, found by its color.
        val half = maxOf(2, maxOf(bitmap.width, bitmap.height) / 150)
        val x0 = (cx - half).coerceAtLeast(0)
        val y0 = (cy - half).coerceAtLeast(0)
        val w = (cx + half).coerceAtMost(bitmap.width - 1) - x0 + 1
        val h = (cy + half).coerceAtMost(bitmap.height - 1) - y0 + 1
        val argb = IntArray(w * h)
        bitmap.getPixels(argb, 0, w, x0, y0, w, h)
        val rgb = FloatArray(argb.size * 3)
        for ((i, c) in argb.withIndex()) {
            rgb[3 * i] = (c shr 16 and 0xFF) / 255f
            rgb[3 * i + 1] = (c shr 8 and 0xFF) / 255f
            rgb[3 * i + 2] = (c and 0xFF) / 255f
        }
        val picked = _state.value.edit.defringe.pick(rgb)
        if (picked == null) {
            _state.update { it.copy(message = Message.FRINGE_NOT_FOUND) }
            return
        }
        updateLive { it.copy(defringe = picked) }
        commit()
    }

    /** The mean color (0..1) of a small square of [bitmap] around source-normalized ([x], [y]). */
    private fun averageColor(bitmap: Bitmap, x: Float, y: Float): Triple<Float, Float, Float> {
        val cx = (x * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
        val cy = (y * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
        // About a fingertip on screen, so one odd pixel does not decide the result.
        val half = maxOf(2, maxOf(bitmap.width, bitmap.height) / 150)
        var r = 0f
        var g = 0f
        var b = 0f
        var n = 0
        for (py in (cy - half)..(cy + half)) for (px in (cx - half)..(cx + half)) {
            if (px !in 0 until bitmap.width || py !in 0 until bitmap.height) continue
            val c = bitmap.getPixel(px, py)
            r += (c shr 16 and 0xFF) / 255f
            g += (c shr 8 and 0xFF) / 255f
            b += (c and 0xFF) / 255f
            n++
        }
        return Triple(r / n, g / n, b / n)
    }

    // --- Adjustments -------------------------------------------------------------------------

    fun autoLight() = autoAdjust(Message.AUTO_LIGHT_UNAVAILABLE) { samples, adjustments ->
        AutoLight.estimate(samples)?.applyTo(adjustments)
    }

    fun autoWhiteBalance() {
        setPicker(Picker.NONE)
        val raw = _state.value.image?.rawColor
        if (raw != null) {
            autoAdjust(Message.AUTO_WB_UNAVAILABLE) { samples, adjustments ->
                RawAutoWhiteBalance.estimate(samples, raw)
                    ?.let { adjustments.copy(rawWhiteBalance = it, temperature = 0f, tint = 0f) }
            }
            return
        }
        autoAdjust(Message.AUTO_WB_UNAVAILABLE) { samples, adjustments ->
            AutoWhiteBalance.estimate(samples)
                ?.let { (temperature, tint) -> adjustments.copy(temperature = temperature, tint = tint) }
        }
    }

    private fun autoAdjust(
        unavailable: Message,
        estimate: (CropSamples, Adjustments) -> Adjustments?,
    ) {
        val start = _state.value
        val image = start.image ?: return
        if (start.autoAdjusting) return
        _state.update { it.copy(autoAdjusting = true) }
        autoAdjustJob = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    estimate(readCropPreview(image, start.edit), start.edit.adjustments)
                }
                val current = _state.value
                if (current.image !== image || current.version != start.version || current.edit !== start.edit) return@launch
                if (result == null) {
                    _state.update { it.copy(message = unavailable) }
                } else if (result != start.edit.adjustments) {
                    updateLive { it.copy(adjustments = result) }
                    commit()
                }
            } finally {
                _state.update { if (it.image === image) it.copy(autoAdjusting = false) else it }
            }
        }
    }

    private fun readCropPreview(image: LoadedImage, edit: EditState): CropSamples {
        val preview = image.preview
        val mapper = GeometryMapper(preview.width, preview.height, image.base, edit.geometry)
        val lens = edit.lensCorrection(image.lens)?.mapping(preview.width, preview.height)
        val scale = minOf(1.0, 384.0 / maxOf(preview.width, preview.height))
        val width = (preview.width * scale).roundToInt().coerceAtLeast(1)
        val height = (preview.height * scale).roundToInt().coerceAtLeast(1)
        val sample = Bitmap.createScaledBitmap(preview, width, height, true)
        try {
            val pixels = IntArray(width * height)
            sample.getPixels(pixels, 0, width, 0, 0, width, height)
            return CropSamples(width, height, pixels, mapper.normalizedOutputToSource(), lens, image.profile)
        } finally {
            if (sample !== preview) sample.recycle()
        }
    }

    /** Live update while a slider moves; [commit] records the step when the finger lifts. */
    fun setParam(spec: ParamSpec, value: Float) = updateLive { e ->
        e.copy(adjustments = spec.set(e.adjustments, value.coerceIn(spec.min, spec.max)))
    }

    /** Live update of the tone curves; [commit] when the drag ends. */
    fun setCurves(curves: Curves) = updateLive { it.copy(adjustments = it.adjustments.copy(curves = curves)) }

    /** Live update of the HSL bands; [commit] when the slider is released. */
    fun setHsl(hsl: Hsl) = updateLive { it.copy(adjustments = it.adjustments.copy(hsl = hsl)) }

    fun selectPointColor(index: Int?) = _state.update { it.copy(selectedPointColor = index) }

    fun setShowPointRange(show: Boolean) = _state.update { it.copy(showPointRange = show) }

    /** Live update of the selected point color; [commit] when the slider is released. */
    fun setPointColor(point: PointColor) {
        val index = _state.value.activePointColor ?: return
        updateLive { e ->
            e.copy(adjustments = e.adjustments.copy(pointColors = e.adjustments.pointColors.mapIndexed { i, p -> if (i == index) point else p }))
        }
    }

    fun deletePointColor() {
        val index = _state.value.activePointColor ?: return
        updateLive { e ->
            e.copy(adjustments = e.adjustments.copy(pointColors = e.adjustments.pointColors.filterIndexed { i, _ -> i != index }))
        }
        _state.update { s ->
            val size = s.edit.adjustments.pointColors.size
            s.copy(selectedPointColor = if (size == 0) null else minOf(index, size - 1), showPointRange = s.showPointRange && size > 0)
        }
        commit()
    }

    fun setColorGrade(grade: ColorGrade) =
        updateLive { it.copy(adjustments = it.adjustments.copy(colorGrade = grade)) }

    fun setMonochrome(mix: MonochromeMix) =
        updateLive { it.copy(adjustments = it.adjustments.copy(monochrome = mix)) }

    fun setCalibration(calibration: Calibration) =
        updateLive { it.copy(adjustments = it.adjustments.copy(calibration = calibration)) }

    /** Turns HDR editing on or off; its range and lift are kept for when it comes back on. */
    fun setHdr(on: Boolean) {
        updateLive { it.copy(adjustments = it.adjustments.copy(hdr = on)) }
        commit()
    }

    fun resetParam(spec: ParamSpec) {
        setParam(spec, spec.default)
        commit()
    }

    fun commit() {
        val edit = _state.value.edit
        history.commit(edit)
        _state.update { it.withHistory() }
        persist(edit)
    }

    fun undo() = applyHistory(history.undo())

    fun redo() = applyHistory(history.redo())

    fun restoreHistory(index: Int) {
        if (index !in _state.value.historyStates.indices) return
        applyHistory(history.goTo(index))
        _state.update { it.copy(selectedMask = null, selectedSpot = null, selectedText = null,
            selectedShape = null, selectedMaskPart = 0, picker = Picker.NONE, lassoDraft = null, quadDraft = null, guidesDraft = null) }
    }

    fun resetAll() {
        updateLive { EditState() }
        commit()
    }

    /** Clears one editing panel, as its reset button in the panel header does. */
    fun resetPanel(panel: ToolGroup) {
        updateLive { PanelReset.panel(it, panel) }
        commit()
    }

    /** Every adjustment back to default, keeping the crop: Lightroom's "Reset adjustments". */
    fun resetAdjustments() {
        updateLive { PanelReset.adjustments(it) }
        _state.update { it.copy(selectedMask = null, selectedSpot = null, selectedText = null, selectedShape = null) }
        commit()
    }

    /** Back to the edit as it was when this photo (or version) was opened, as a new undoable step. */
    fun resetToOpen() {
        val opened = history.states.firstOrNull() ?: return
        updateLive { opened }
        _state.update { it.copy(selectedMask = null, selectedSpot = null, selectedText = null, selectedShape = null) }
        commit()
    }

    fun copyAdjustments(groups: Set<AdjustmentGroup>) {
        val current = _state.value
        if (current.image == null || groups.isEmpty()) return
        prefs.copiedAdjustments = CopiedAdjustments(current.edit.adjustments, groups)
        _state.update { it.copy(hasCopiedAdjustments = true, message = Message.ADJUSTMENTS_COPIED) }
    }

    fun pasteAdjustments() {
        val copied = prefs.copiedAdjustments ?: return
        updateLive { it.copy(adjustments = copied.applyTo(it.adjustments)) }
        commit()
        _state.update { it.copy(message = Message.ADJUSTMENTS_PASTED) }
    }

    // --- Assistant ---------------------------------------------------------------------------

    fun setAssistantOpen(open: Boolean) = _state.update { it.copy(assistantOpen = open) }

    /** Does what [advice] says, with the tool a user would pick for it. */
    fun followAdvice(advice: Advice) {
        val s = _state.value
        if (s.image == null) return
        when (advice.kind) {
            AdviceKind.STRAIGHTEN -> autoStraighten()
            AdviceKind.LENS -> setLensCorrection(true)
            AdviceKind.BRIGHTEN, AdviceKind.DARKEN -> autoLight()
            AdviceKind.WHITE_BALANCE -> autoWhiteBalance()
            AdviceKind.SKY, AdviceKind.SUBJECT_LIGHT, AdviceKind.SUBJECT_POP -> {
                val key = EditAdvisor.presetKey(advice.kind) ?: return
                Preset.ALL_BUILT_IN[Preset.builtInId(key)]?.let(::applyPreset)
            }
            else -> {
                if (EditAdvisor.apply(advice, s.edit) == null) return
                updateLive { e -> EditAdvisor.apply(advice, e) ?: e }
                commit()
            }
        }
    }

    fun dismissAdvice(kind: AdviceKind) = _state.update { it.copy(dismissedAdvice = it.dismissedAdvice + kind) }

    /**
     * The temperature correction auto white balance would make on [image] as it came, if it
     * would make one worth advice; see [PhotoFacts.whiteBalanceFix].
     */
    private fun whiteBalanceFix(image: LoadedImage): Float? = runCatching {
        val samples = readCropPreview(image, EditState())
        val raw = image.rawColor
        if (raw != null) {
            val wb = RawAutoWhiteBalance.estimate(samples, raw) ?: return@runCatching null
            // A RAW photo's correction is in kelvin: worth it when it moves the light enough to see.
            val asShot = raw.temperatureOf(raw.asShot).first.toFloat()
            if (asShot <= 0f || wb.kelvin <= 0f || abs(wb.kelvin - asShot) / asShot < 0.06f) null else (wb.kelvin - asShot) / asShot
        } else {
            val (temperature, tint) = AutoWhiteBalance.estimate(samples) ?: return@runCatching null
            if (maxOf(abs(temperature), abs(tint)) < EditAdvisor.MIN_WHITE_BALANCE_FIX) null else temperature
        }
    }.getOrNull()

    /** The ISO the photo at [uri] was taken at, from its EXIF data. */
    private fun readIso(uri: Uri): Int? = runCatching {
        getApplication<Application>().contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }
        }
    }.getOrNull()

    // --- Looks: presets and LUTs ---------------------------------------------------------------

    /**
     * Applies [preset]. An adaptive preset that only adds masks is taken off again by a second
     * tap, as long as its masks are as it added them.
     */
    fun applyPreset(preset: Preset) {
        val s = _state.value
        if (s.image == null) return
        if (!preset.global && preset.isApplied(s.edit)) {
            updateLive { preset.removeFrom(it) }
            _state.update { it.copy(selectedMask = null) }
            commit()
            return
        }
        val missing = preset.missingRoom(s.edit)
        val label = preset.builtIn?.let { getApplication<Application>().getString(presetLabel(it)) } ?: preset.name
        updateLive { preset.applyTo(it, label) }
        _state.update {
            it.copy(
                message = when {
                    missing > 0 -> Message.MASKS_FULL
                    preset.adaptive -> Message.PRESET_MASK_ADDED
                    else -> it.message
                },
            )
        }
        commit()
    }

    /**
     * Saves the current adjustments as a preset named [name]; with [withMasks] it also keeps
     * the masks that adapt to other photos (see [Preset.adaptable]).
     */
    fun savePreset(name: String, withMasks: Boolean = false) {
        val edit = _state.value.edit
        val masks = if (withMasks) edit.masks.filter { it.enabled }.mapNotNull { Preset.adaptable(it) } else emptyList()
        changePresets(Message.PRESET_SAVED) {
            library.savePreset(Preset(id = "", name = name, adjustments = edit.adjustments, masks = masks))
        }
    }

    /** Saves the selected mask alone as an adaptive preset named [name], if it adapts. */
    fun saveMaskPreset(name: String) {
        val s = _state.value
        val local = s.activeMask?.let { s.edit.masks[it] }?.let { Preset.adaptable(it) } ?: return
        changePresets(Message.PRESET_SAVED) {
            library.savePreset(Preset(id = "", name = name, masks = listOf(local.copy(name = "")), global = false))
        }
    }

    fun deletePreset(preset: Preset) = changePresets { library.deletePreset(preset.id) }
    fun renamePreset(id: String, name: String) = changePresets { library.renamePreset(id, name) }
    fun duplicatePreset(id: String, name: String) = changePresets(Message.PRESET_SAVED) { library.duplicatePreset(id, name) }

    private fun changePresets(message: Message? = null, change: () -> Unit) {
        viewModelScope.launch {
            try {
                val presets = withContext(saveDispatcher) { change(); library.userPresets() }
                _state.update { it.copy(userPresets = presets, message = message ?: it.message) }
            } catch (e: java.io.IOException) {
                Log.w(TAG, "Cannot update presets", e)
                _state.update { it.copy(message = Message.PRESET_FAILED) }
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Cannot update presets", e)
                _state.update { it.copy(message = Message.PRESET_FAILED) }
            }
        }
    }

    /**
     * Converts the Lightroom presets at [uris] (.xmp or .lrtemplate) into user presets. A
     * single preset is also applied to the photo, as an imported LUT is.
     */
    fun importLightroomPresets(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val results = withContext(saveDispatcher) {
                uris.mapNotNull { uri ->
                    try {
                        library.importLightroomPreset(uri)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot import Lightroom preset $uri", e)
                        null
                    }
                }
            }
            val presets = withContext(saveDispatcher) { library.userPresets() }
            val partial = results.size < uris.size || results.any { it.second.skipped.isNotEmpty() }
            _state.update {
                it.copy(
                    userPresets = presets,
                    message = when {
                        results.isEmpty() -> Message.XMP_INVALID
                        partial -> Message.XMP_IMPORTED_PARTIAL
                        else -> Message.XMP_IMPORTED
                    },
                )
            }
            results.singleOrNull()?.let { (preset, _) -> if (uris.size == 1) applyImported(preset) }
        }
    }

    private fun applyImported(preset: Preset) {
        if (_state.value.image == null) return
        updateLive { preset.applyTo(it, preset.name) }
        commit()
    }

    /**
     * Imports the .cube file at [uri] and applies it to the photo, or every table of a zip of
     * them (such as Photograin's LUT pack), applying none.
     */
    fun importLut(uri: Uri) {
        viewModelScope.launch {
            try {
                val added = withContext(Dispatchers.IO) { library.importLuts(uri) }
                val luts = withContext(Dispatchers.IO) { library.luts() }
                val single = added.singleOrNull()
                _state.update { it.copy(luts = luts, message = if (single != null) Message.LUT_IMPORTED else Message.LUT_PACK_IMPORTED) }
                if (single != null) selectLut(single)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot import LUT $uri", e)
                _state.update { it.copy(message = Message.LUT_INVALID) }
            }
        }
    }

    /** Applies [entry] at full strength, or removes the LUT when null. */
    fun selectLut(entry: LutEntry?) {
        updateLive { e ->
            val look = if (entry == null) Look() else Look(lutId = entry.id, name = entry.name, amount = 1f)
            e.copy(adjustments = e.adjustments.copy(look = look))
        }
        commit()
    }

    // --- RAW white balance -------------------------------------------------------------------

    /**
     * Applies a RAW white balance preset. The relative temperature and tint go back to zero,
     * since a RAW file shows its temperature in kelvin instead.
     */
    fun setRawWhiteBalance(preset: WbPreset) {
        val raw = _state.value.image?.rawColor ?: return
        setPicker(Picker.NONE)
        if (preset == WbPreset.AUTO) {
            autoWhiteBalance()
            return
        }
        val current = _state.value.edit.adjustments.rawWhiteBalance
        val wb = if (preset == WbPreset.CUSTOM) {
            raw.displayed(current).let { (k, t) -> RawWhiteBalance(WbPreset.CUSTOM, k, t) }
        } else {
            RawWhiteBalance(preset)
        }
        updateLive { e -> e.copy(adjustments = e.adjustments.copy(rawWhiteBalance = wb, temperature = 0f, tint = 0f)) }
        commit()
    }

    /** Live update of a RAW file's temperature or tint, which makes the balance custom; [commit] at the end. */
    fun setRawTemperature(kelvin: Float? = null, tint: Float? = null) {
        val raw = _state.value.image?.rawColor ?: return
        updateLive { e ->
            val (k, t) = raw.displayed(e.adjustments.rawWhiteBalance)
            val wb = RawWhiteBalance(
                WbPreset.CUSTOM,
                (kelvin ?: k).coerceIn(RawWhiteBalance.MIN_KELVIN, RawWhiteBalance.MAX_KELVIN),
                (tint ?: t).coerceIn(-RawWhiteBalance.MAX_TINT, RawWhiteBalance.MAX_TINT),
            )
            e.copy(adjustments = e.adjustments.copy(rawWhiteBalance = wb))
        }
    }

    // --- Profiles ------------------------------------------------------------------------------

    /** Applies the built-in profile [id] at full strength. */
    fun selectProfile(id: String) {
        updateLive { e -> e.copy(adjustments = e.adjustments.copy(profile = Profile(id = id))) }
        commit()
    }

    /** Uses the imported table [entry] as the profile. */
    fun selectProfileLut(entry: LutEntry) {
        updateLive { e -> e.copy(adjustments = e.adjustments.copy(profile = Profile(lutId = entry.id, name = entry.name))) }
        commit()
    }

    /** Imports a camera profile (.dcp) or a .cube table at [uri] and uses it as the profile. */
    fun importProfile(uri: Uri) {
        viewModelScope.launch {
            try {
                val entry = withContext(Dispatchers.IO) { library.importLut(uri) }
                val luts = withContext(Dispatchers.IO) { library.luts() }
                _state.update { it.copy(luts = luts, message = Message.PROFILE_IMPORTED) }
                selectProfileLut(entry)
            } catch (e: Exception) {
                Log.w(TAG, "Cannot import profile $uri", e)
                _state.update { it.copy(message = Message.PROFILE_INVALID) }
            }
        }
    }

    /** Live update of the profile strength; [commit] when the slider is released. */
    fun setProfileAmount(amount: Float) = updateLive { e ->
        val profile = e.adjustments.profile
        e.copy(adjustments = e.adjustments.copy(profile = profile.copy(amount = amount.coerceIn(0f, Profile.MAX_AMOUNT))))
    }

    /** Live update of the LUT strength; [commit] when the slider is released. */
    fun setLookAmount(amount: Float) = updateLive { e ->
        e.copy(adjustments = e.adjustments.copy(look = e.adjustments.look.copy(amount = amount.coerceIn(0f, 1f))))
    }

    fun deleteLut(entry: LutEntry) {
        if (_state.value.edit.adjustments.look.lutId == entry.id) selectLut(null)
        if (_state.value.edit.adjustments.profile.lutId == entry.id) selectProfile(Profiles.DEFAULT)
        viewModelScope.launch {
            val luts = withContext(Dispatchers.IO) {
                library.deleteLut(entry.id)
                library.luts()
            }
            _state.update { it.copy(luts = luts) }
        }
    }

    // --- Local adjustments -------------------------------------------------------------------

    /** Adds a mask of [type] over the visible part of the photo and selects it. */
    fun addMask(type: MaskType) {
        val image = _state.value.image ?: return
        val m = mapper() ?: return
        if (_state.value.edit.masks.size >= LocalAdjustment.MAX) return
        val local = LocalAdjustment.create(type, m.normalizedOutputToSource(), image.preview.width, image.preview.height)
        updateLive { it.copy(masks = it.masks + local) }
        _state.update { it.copy(selectedMaskPart = 0, selectedMask = it.edit.masks.lastIndex) }
        commit()
    }

    fun selectMask(index: Int?) = _state.update { it.copy(selectedMaskPart = 0, selectedMask = index, picker = Picker.NONE) }

    fun selectMaskPart(index: Int) = _state.update { it.copy(selectedMaskPart = index, picker = Picker.NONE, lassoDraft = null) }

    fun addMaskPart(type: MaskType, operation: MaskOperation) {
        val s = _state.value
        val index = s.activeMask ?: return
        val image = s.image ?: return
        val m = mapper() ?: return
        if (s.edit.masks[index].mask.parts.size >= Mask.MAX_PARTS) return
        val shape = LocalAdjustment.create(type, m.normalizedOutputToSource(), image.preview.width, image.preview.height).mask.copy(range = MaskRange())
        updateMask { it.copy(mask = it.mask.copy(parts = it.mask.parts + MaskPart(shape, operation))) }
        _state.update { it.copy(selectedMaskPart = it.edit.masks[index].mask.parts.size, picker = Picker.NONE, showMask = true) }
        commit()
    }

    fun renameMask(name: String) {
        updateMask { it.copy(name = name.trim().take(60)) }
        commit()
    }

    fun enableMask(enabled: Boolean) {
        updateMask { it.copy(enabled = enabled) }
        if (!enabled) _state.update { it.copy(showMask = false) }
        commit()
    }

    fun moveMaskPart(direction: Int) {
        if (direction != -1 && direction != 1) return
        val s = _state.value
        val index = s.activeMask ?: return
        val part = s.activeMaskPart - 1
        val mask = s.edit.masks[index].mask
        val moved = mask.movePart(part, part + direction)
        if (moved === mask) return
        updateMask { it.copy(mask = moved) }
        selectMaskPart(part + direction + 1)
        commit()
    }

    fun deleteMaskPart() {
        val part = _state.value.activeMaskPart
        if (part == 0) return
        updateMask { it.copy(mask = it.mask.copy(parts = it.mask.parts.filterIndexed { i, _ -> i != part - 1 })) }
        selectMaskPart(0)
        commit()
    }

    fun duplicateMask(index: Int, name: String) {
        val s = _state.value
        val duplicated = s.edit.duplicateMask(index, name)
        if (duplicated === s.edit) return
        updateLive { it.duplicateMask(index, name) }
        _state.update { it.copy(selectedMask = it.edit.masks.lastIndex, selectedMaskPart = 0, picker = Picker.NONE, lassoDraft = null) }
        commit()
    }

    fun deleteMask(index: Int) {
        if (index !in _state.value.edit.masks.indices) return
        updateLive { e -> e.copy(masks = e.masks.filterIndexed { i, _ -> i != index }) }
        _state.update { it.copy(selectedMask = null) }
        commit()
    }

    // Changing what a mask does turns it on, so the change shows: a duplicate starts off.

    /** Live update of a local slider; [commit] when it is released. */
    fun setMaskParam(spec: LocalParamSpec, value: Float) = updateMask { spec.set(it, value.coerceIn(spec.min, spec.max)).copy(enabled = true) }

    fun resetMaskParam(spec: LocalParamSpec) {
        setMaskParam(spec, spec.get(LocalAdjustment()))
        commit()
    }

    /** Live update of the selected mask's own tone curve; commit() when the drag ends. */
    fun setMaskCurves(curves: Curves) = updateMask { it.copy(curves = curves, enabled = true) }

    /** Live update of the selected mask's own color grading; commit() when the drag ends. */
    fun setMaskColorGrade(grade: ColorGrade) = updateMask { it.copy(colorGrade = grade, enabled = true) }

    /** Live update of the selected mask's shape, from its handles or the feather slider. */
    fun setMaskShape(mask: Mask) = updateSelection { it.copy(mask = mask) }

    fun setMaskInvert(invert: Boolean) {
        updateMask { it.copy(mask = it.mask.copy(invert = invert)) }
        commit()
    }

    /**
     * Cuts the photo out along the selected mask: outside it, [background] (in [color] for
     * [Background.COLOR]). Only one mask cuts out, so the others go back to keeping theirs.
     */
    fun setMaskBackground(background: Background, color: Int? = null) {
        val index = _state.value.activeMask ?: return
        updateLive { e ->
            e.copy(masks = e.masks.mapIndexed { i, l ->
                when {
                    i == index -> l.copy(background = background, backgroundColor = color ?: l.backgroundColor)
                    background != Background.KEEP -> l.copy(background = Background.KEEP)
                    else -> l
                }
            })
        }
        commit()
    }

    /**
     * Puts the picture at [uri] behind the subject of the selected mask: it is copied into the
     * app (see Backdrops) and fills the frame outside the mask.
     */
    fun setMaskBackgroundImage(uri: Uri) {
        val index = _state.value.activeMask ?: return
        val image = _state.value.image ?: return
        val version = _state.value.version
        val mask = _state.value.edit.masks[index].mask
        _state.update { it.copy(importingBackdrop = true) }
        viewModelScope.launch {
            val id = withContext(Dispatchers.IO) { Backdrops.import(getApplication(), uri) }
            _state.update { it.copy(importingBackdrop = false) }
            if (id == null) {
                _state.update { it.copy(message = Message.BACKDROP_FAILED) }
                return@launch
            }
            // The photo or the mask list may have changed while the picture was copied.
            if (!isStill(image, version) || _state.value.edit.masks.getOrNull(index)?.mask != mask) return@launch
            updateLive { e ->
                e.copy(masks = e.masks.mapIndexed { i, l ->
                    when {
                        i == index -> l.copy(background = Background.IMAGE, backgroundImage = id)
                        l.background != Background.KEEP -> l.copy(background = Background.KEEP)
                        else -> l
                    }
                })
            }
            commit()
        }
    }

    /** Turns on (or off, with null) moving [target] with gestures on the photo. */
    fun setPlacing(target: PlaceTarget?) = _state.update { it.copy(placing = target) }

    /**
     * Moves the subject or the picture behind it of the cutout by ([dx], [dy]) of the frame,
     * scales it by [zoom] and turns it by [degrees]; [commit] when the gesture ends.
     */
    fun movePlacement(target: PlaceTarget, dx: Float, dy: Float, zoom: Float, degrees: Float) =
        updatePlacement(target) { it.moved(dx, dy, zoom, degrees) }

    /** Puts [target] back where it was. */
    fun resetPlacement(target: PlaceTarget) {
        updatePlacement(target) { Placement() }
        commit()
    }

    private fun updatePlacement(target: PlaceTarget, transform: (Placement) -> Placement) {
        updateLive { e ->
            val index = LocalAdjustment.cutoutIndex(e.masks)
            if (index < 0) return@updateLive e
            e.copy(masks = e.masks.mapIndexed { i, l ->
                when {
                    i != index -> l
                    target == PlaceTarget.SUBJECT -> l.copy(subjectPlacement = transform(l.subjectPlacement))
                    else -> l.copy(backgroundPlacement = coveringBackdrop(e, transform(l.backgroundPlacement)))
                }
            })
        }
    }

    /**
     * [placement] of the picture behind the cutout, held back so the picture still covers the
     * whole frame of [edit]: dragged or turned too far it would leave an empty, black part.
     */
    private fun coveringBackdrop(edit: EditState, placement: Placement): Placement {
        val backdrop = _state.value.backdrop ?: return placement
        val out = mapper(edit.geometry)?.outputSize ?: return placement
        return ShaderParams.coveringBackdrop(out.width, out.height, backdrop.width, backdrop.height, placement)
    }

    /** Adds a subject mask that removes the background, with no other change, and selects it. */
    fun removeBackground() {
        val s = _state.value
        if (s.image == null || s.edit.masks.size >= LocalAdjustment.MAX) return
        val local = LocalAdjustment(mask = Mask(MaskType.SUBJECT), background = Background.TRANSPARENT)
        updateLive { e -> e.copy(masks = e.masks.map { it.copy(background = Background.KEEP) } + local) }
        _state.update { it.copy(selectedMaskPart = 0, selectedMask = it.edit.masks.lastIndex, tool = ToolGroup.LOCAL, retouchMode = false) }
        commit()
    }

    /**
     * Adds a mask that defocuses everything but the subject, like a wide-open portrait lens,
     * and selects it. The subject is found by the model; the brush refines it.
     */
    fun blurBackground() {
        val s = _state.value
        if (s.image == null || s.edit.masks.size >= LocalAdjustment.MAX) return
        updateLive { e -> e.copy(masks = e.masks + LocalAdjustment.backgroundBlur()) }
        _state.update { it.copy(selectedMaskPart = 0, selectedMask = it.edit.masks.lastIndex, tool = ToolGroup.LOCAL, retouchMode = false) }
        commit()
    }

    /**
     * Adds a lens blur by depth and selects it: sharp at one distance and more defocused the
     * farther in front or behind, like a wide-open lens. It focuses on the subject when the
     * depth and the subject are known, else on the nearest part of the scene; a tap on the
     * photo moves the focus.
     */
    fun blurByDepth() {
        val s = _state.value
        if (s.image == null || s.edit.masks.size >= LocalAdjustment.MAX) return
        val focus = s.subjects.depth?.let { depth -> s.subjects.main?.let { subjectFocus(depth, it) } }
        val blur = LocalAdjustment.depthBlur(focus?.depth ?: 0.9f)
        updateLive { e -> e.copy(masks = e.masks + if (focus == null) blur else blur.copy(mask = blur.mask.copy(points = listOf(focus.x, focus.y)))) }
        _state.update { it.copy(selectedMaskPart = 0, selectedMask = it.edit.masks.lastIndex, tool = ToolGroup.LOCAL, retouchMode = false) }
        commit()
    }

    /** Where to focus on [subject]: its middle, source-normalized, and its typical depth. */
    private class Focus(val x: Float, val y: Float, val depth: Float)

    /** The focus on what [subject] covers, or null when it covers nothing. */
    private fun subjectFocus(depth: DepthMap, subject: SubjectMask): Focus? {
        val w = depth.width
        val sized = subject.resizedTo(w, depth.height)
        val cells = depth.map.data.indices.filter { (sized.data[it].toInt() and 0xFF) >= 128 }
        if (cells.isEmpty()) return null
        val values = cells.map { depth.map.data[it].toInt() and 0xFF }.sorted()
        return Focus(
            (cells.sumOf { (it % w).toLong() } / cells.size + 0.5f) / w,
            (cells.sumOf { (it / w).toLong() } / cells.size + 0.5f) / depth.height,
            values[values.size / 2] / 255f,
        )
    }

    /**
     * A tap on the selected depth mask at source-normalized ([x], [y]): its range moves to
     * the depth there, keeping its width, so a lens blur by depth focuses on what was tapped.
     */
    fun focusAt(x: Float, y: Float) {
        val depth = _state.value.subjects.depth ?: return
        val d = depth.depthAt(x, y)
        updateSelection { it.copy(mask = it.mask.copy(depth = it.mask.depth.focusedOn(d), points = listOf(x, y))) }
        commit()
    }

    fun setBrush(brush: BrushSettings) = _state.update { it.copy(brush = brush) }

    /** Starts a stroke on the selected brush mask at source-normalized ([x], [y]). */
    fun beginStroke(x: Float, y: Float, radius: Float) {
        val b = _state.value.brush
        val stroke = BrushStroke(listOf(x, y), radius, b.hardness, b.erase)
        _state.update { it.copy(maskDragging = true) }
        updateSelection { it.copy(mask = it.mask.copy(strokes = it.mask.strokes + stroke)) }
    }

    /** Extends the stroke being painted, skipping points too close to the last one. */
    fun extendStroke(x: Float, y: Float) = updateSelection { local ->
        val strokes = local.mask.strokes
        val last = strokes.lastOrNull() ?: return@updateSelection local
        val n = last.points.size
        val dx = x - last.points[n - 2]
        val dy = y - last.points[n - 1]
        // A fifth of the radius between points; the radius is in long-edge units, close enough here.
        val step = last.radius * 0.2f
        if (dx * dx + dy * dy < step * step) return@updateSelection local
        val grown = last.copy(points = PointList.plus(last.points, x, y))
        local.copy(mask = local.mask.copy(strokes = strokes.dropLast(1) + grown))
    }

    fun endStroke() = setMaskDragging(false)

    /**
     * A tap on the selected subject mask at source-normalized ([x], [y]): it selects the
     * object there, or with the eraser leaves that part out of the object.
     */
    fun tapObject(x: Float, y: Float) {
        if (!ObjectSelector.available) return
        val points = _state.value.activeMask?.let { _state.value.editingMasks[it].mask.points } ?: return
        // Leaving something out only means something once there is an object.
        val include = _state.value.brush.erase.not() || points.isEmpty()
        updateSelection { it.copy(mask = it.mask.copy(points = it.mask.points + listOf(x, y, if (include) 1f else 0f))) }
        commit()
    }

    /** Goes back from the object tapped to the photo's main subject. */
    fun clearObject() {
        updateSelection { it.copy(mask = it.mask.copy(points = emptyList())) }
        commit()
    }

    /** Starts tracing a lasso on the selected brush mask at source-normalized ([x], [y]). */
    fun beginLasso(x: Float, y: Float) = _state.update { it.copy(lassoDraft = listOf(x, y)) }

    /** Extends the lasso, skipping points too close to the last one. */
    fun extendLasso(x: Float, y: Float) = _state.update { s ->
        val points = s.lassoDraft ?: return@update s
        val dx = x - points[points.size - 2]
        val dy = y - points[points.size - 1]
        if (dx * dx + dy * dy < LASSO_STEP * LASSO_STEP) s else s.copy(lassoDraft = points + listOf(x, y))
    }

    /** Closes the lasso and fills (or, with the eraser, clears) what it surrounds. */
    fun endLasso() {
        val points = _state.value.lassoDraft ?: return
        _state.update { it.copy(lassoDraft = null) }
        if (points.size < 6) return
        val stroke = BrushStroke(points, radius = 0f, erase = _state.value.brush.erase, fill = true)
        updateSelection { it.copy(mask = it.mask.copy(strokes = it.mask.strokes + stroke)) }
        commit()
    }

    fun setShowMask(show: Boolean) = _state.update { it.copy(showMask = show) }

    fun setMaskDragging(dragging: Boolean) {
        _state.update { it.copy(maskDragging = dragging) }
        if (!dragging) commit()
    }

    private fun updateSelection(transform: (LocalAdjustment) -> LocalAdjustment) {
        val part = _state.value.activeMaskPart
        updateMask { local -> local.copy(mask = local.mask.withSelection(part, transform(local.copy(mask = local.mask.selection(part))).mask)) }
    }

    private fun updateMask(transform: (LocalAdjustment) -> LocalAdjustment) {
        val index = _state.value.activeMask ?: return
        updateLive { e -> e.copy(masks = e.masks.mapIndexed { i, l -> if (i == index) transform(l) else l }) }
    }

    // --- Healing and clone ---------------------------------------------------------------------

    fun setRetouchMode(on: Boolean) = _state.update { it.copy(retouchMode = on) }

    /**
     * Adds a spot at source-normalized ([x], [y]) of [radius] long-edge units, taking its
     * source from the best matching nearby area, and selects it. A red-eye spot instead snaps
     * to the red pupil near the tap and takes its size.
     */
    fun addSpot(x: Float, y: Float, radius: Float) {
        val s = _state.value
        val image = s.image ?: return
        if (s.edit.retouch.size >= Retouch.MAX_SPOTS) return
        val type = s.spotType
        if (type == RetouchType.REMOVE) {
            // A tap removes what is under the brush.
            beginRemoval(x, y, radius)
            endRemoval()
            return
        }
        viewModelScope.launch {
            val bitmap = s.retouchedPreview ?: s.basePreview ?: image.preview
            val spot = withContext(Dispatchers.Default) {
                if (type == RetouchType.RED_EYE) {
                    redEyeSpot(bitmap, x, y, radius)
                } else {
                    val (sx, sy) = findSpotSource(bitmap, x, y, radius, type)
                    RetouchSpot(type, x, y, sx, sy, radius)
                }
            }
            if (!isStill(image, s.version)) return@launch
            updateLive { it.copy(retouch = it.retouch + spot) }
            _state.update { it.copy(selectedSpot = it.edit.retouch.lastIndex) }
            commit()
        }
    }

    /** Starts painting over an object to remove, at source-normalized ([x], [y]). */
    fun beginRemoval(x: Float, y: Float, radius: Float) =
        _state.update { it.copy(removeDraft = BrushStroke(listOf(x, y), radius, Removal.HARDNESS)) }

    /** Extends the removal stroke, skipping points too close to the last one. */
    fun extendRemoval(x: Float, y: Float) = _state.update { s ->
        val last = s.removeDraft ?: return@update s
        val n = last.points.size
        val dx = x - last.points[n - 2]
        val dy = y - last.points[n - 1]
        val step = last.radius * 0.2f
        if (dx * dx + dy * dy < step * step) s else s.copy(removeDraft = last.copy(points = PointList.plus(last.points, x, y)))
    }

    /**
     * Turns the stroke just painted into a removal: added to the selected removal spot when it
     * touches it, so a large object can be painted in several strokes and filled at once, or
     * a new spot otherwise.
     */
    fun endRemoval() {
        val s = _state.value
        val stroke = s.removeDraft ?: return
        _state.update { it.copy(removeDraft = null) }
        val image = s.image ?: return
        val w = image.preview.width
        val h = image.preview.height
        val selected = s.activeSpot?.let { s.edit.retouch[it] }?.takeIf { it.type == RetouchType.REMOVE }
        val touches = selected != null && overlaps(Removal.bounds(selected.strokes, w, h), Removal.bounds(listOf(stroke), w, h))
        val strokes = if (touches) selected!!.strokes + stroke else listOf(stroke)
        val (cx, cy, r) = Removal.circle(strokes, w, h) ?: return
        val spot = RetouchSpot(RetouchType.REMOVE, cx, cy, cx, cy, r, strokes = strokes)
        if (touches) {
            setSpot(spot)
        } else {
            if (s.edit.retouch.size >= Retouch.MAX_SPOTS) return
            updateLive { it.copy(retouch = it.retouch + spot) }
            _state.update { it.copy(selectedSpot = it.edit.retouch.lastIndex) }
        }
        commit()
    }

    private fun overlaps(a: DoubleArray?, b: DoubleArray?): Boolean =
        a != null && b != null && a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]

    /** Where a heal or clone spot at ([x], [y]) should take its patch from, source-normalized. */
    private fun findSpotSource(bitmap: Bitmap, x: Float, y: Float, radius: Float, type: RetouchType): Pair<Float, Float> {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return spotSource(pixels, w, h, x, y, radius, type)
    }

    /** [findSpotSource] on the [w] x [h] ARGB [pixels] of the picture. */
    private fun spotSource(pixels: IntArray, w: Int, h: Int, x: Float, y: Float, radius: Float, type: RetouchType): Pair<Float, Float> {
        val rPx = radius * maxOf(w, h).toDouble()
        return Retouch.findSource(w, h, x * w.toDouble(), y * h.toDouble(), rPx, type == RetouchType.HEAL) { px, py ->
            rgbAt(pixels[py * w + px])
        }.let { (a, b) -> (a / w).toFloat() to (b / h).toFloat() }
    }

    /**
     * A red-eye spot for a tap at ([x], [y]): fitted to the red pupil within twice the brush
     * [radius] of it, or the brush circle itself when there is no red there.
     */
    private fun redEyeSpot(bitmap: Bitmap, x: Float, y: Float, radius: Float): RetouchSpot {
        val w = bitmap.width
        val h = bitmap.height
        val long = maxOf(w, h).toDouble()
        val reach = maxOf(2.0 * radius * long, 6.0)
        val left = (x * w - reach).toInt().coerceIn(0, w - 1)
        val top = (y * h - reach).toInt().coerceIn(0, h - 1)
        val cw = (x * w + reach).toInt().coerceIn(left + 1, w) - left
        val ch = (y * h + reach).toInt().coerceIn(top + 1, h) - top
        val pixels = IntArray(cw * ch)
        bitmap.getPixels(pixels, 0, cw, left, top, cw, ch)
        val found = Retouch.findRedEye(cw, ch, x * w.toDouble() - left, y * h.toDouble() - top, reach) { px, py ->
            rgbAt(pixels[py * cw + px])
        }
        if (found == null) return RetouchSpot(RetouchType.RED_EYE, x, y, x, y, radius)
        val (cx, cy, r) = found
        val sx = ((cx + left) / w).toFloat()
        val sy = ((cy + top) / h).toFloat()
        return RetouchSpot(RetouchType.RED_EYE, sx, sy, sx, sy, (r / long).toFloat(), feather = 0.3f)
    }

    private fun rgbAt(c: Int) =
        floatArrayOf(((c shr 16) and 0xFF).toFloat(), ((c shr 8) and 0xFF).toFloat(), (c and 0xFF).toFloat())

    fun selectSpot(index: Int?) = _state.update { it.copy(selectedSpot = index) }

    /** Live change of the selected spot, from dragging it or the panel; [commit] when done. */
    fun setSpot(spot: RetouchSpot) {
        val index = _state.value.activeSpot ?: return
        updateLive { e -> e.copy(retouch = e.retouch.mapIndexed { i, old -> if (i == index) spot else old }) }
    }

    fun deleteSpot(index: Int) {
        if (index !in _state.value.edit.retouch.indices) return
        updateLive { e -> e.copy(retouch = e.retouch.filterIndexed { i, _ -> i != index }) }
        _state.update { it.copy(selectedSpot = null) }
        commit()
    }

    /**
     * Type of the selected spot (if any) and of the next ones. A spot turned into red eye takes
     * its source from itself; one turned back gets a source of its own again.
     */
    fun setSpotType(type: RetouchType) {
        _state.update { it.copy(spotType = type) }
        val s = _state.value
        val index = s.activeSpot ?: return
        val spot = s.edit.retouch[index]
        when {
            type == spot.type -> return
            // A removal is painted, the others are circles: neither turns into the other.
            type == RetouchType.REMOVE || spot.type == RetouchType.REMOVE -> {
                _state.update { it.copy(selectedSpot = null) }
                return
            }
            type == RetouchType.RED_EYE -> setSpot(spot.copy(type = type, sourceX = spot.x, sourceY = spot.y))
            spot.type == RetouchType.RED_EYE -> {
                val bitmap = s.retouchedPreview ?: s.basePreview ?: return
                viewModelScope.launch {
                    val (sx, sy) = withContext(Dispatchers.Default) { findSpotSource(bitmap, spot.x, spot.y, spot.radius, type) }
                    if (_state.value.image !== s.image || _state.value.version != s.version) return@launch
                    if (_state.value.activeSpot != index || _state.value.edit.retouch.getOrNull(index) != spot) return@launch
                    setSpot(spot.copy(type = type, sourceX = sx, sourceY = sy))
                    commit()
                }
                return
            }
            else -> setSpot(spot.copy(type = type))
        }
        commit()
    }

    fun setSpotSize(size: Float) = _state.update { it.copy(spotSize = size) }

    // --- Removing distractions -----------------------------------------------------------------

    fun setShowSpots(on: Boolean) = _state.update { it.copy(showSpots = on) }

    fun setSpotSensitivity(value: Float) = _state.update { it.copy(spotSensitivity = value.coerceIn(0f, 1f)) }

    /**
     * Finds the people of the photo with the masks pack and adds a removal for each, except
     * the subject and those too small or too large ([Distractions.removable]) and those already
     * covered by a removal. Each is its own spot, so one to keep can be deleted.
     */
    fun removePeople() {
        val s = _state.value
        val image = s.image ?: return
        val preview = image.preview
        if (s.findingDistractions != null || !ObjectRemover.available) return
        _state.update { it.copy(findingDistractions = Distraction.PEOPLE, selectedSpot = null) }
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) {
                runCatching {
                    val mask = SceneSegmenter.people(getApplication(), preview, image.base)
                    val people = Distractions.removable(Distractions.people(mask.data, mask.width, mask.height), mask.width * mask.height)
                    people.map { Distractions.strokes(it, mask.width, mask.height) }
                }.onFailure { if (it !is SceneSegmenter.MissingPack) Log.e(TAG, "Cannot find people", it) }
            }
            _state.update { it.copy(findingDistractions = null) }
            val current = _state.value
            if (current.image?.preview !== preview) return@launch
            val all = found.getOrNull()
            if (all == null) {
                val missing = found.exceptionOrNull() is SceneSegmenter.MissingPack
                _state.update { it.copy(message = if (missing) Message.MASKS_PACK_MISSING else Message.DISTRACTIONS_FAILED) }
                return@launch
            }
            val w = preview.width
            val h = preview.height
            val existing = current.edit.retouch
            val spots = all.mapNotNull { strokes ->
                val (cx, cy, r) = Removal.circle(strokes, w, h) ?: return@mapNotNull null
                RetouchSpot(RetouchType.REMOVE, cx, cy, cx, cy, r, strokes = strokes)
            }.filter { spot -> existing.none { it.type == RetouchType.REMOVE && covers(it, spot.x, spot.y, w, h) } }
                .take(Retouch.MAX_SPOTS - existing.size)
            if (spots.isEmpty()) {
                _state.update { it.copy(message = Message.PEOPLE_NOT_FOUND) }
                return@launch
            }
            updateLive { it.copy(retouch = it.retouch + spots) }
            commit()
        }
    }

    /**
     * Finds specks of sensor dust on the retouched preview ([Distractions.dust], as faint as
     * [EditorUiState.spotSensitivity] allows) and heals each with a matching nearby patch.
     */
    fun removeDust() {
        val s = _state.value
        val image = s.image ?: return
        if (s.findingDistractions != null) return
        val room = Retouch.MAX_SPOTS - s.edit.retouch.size
        if (room <= 0) return
        val bitmap = s.retouchedPreview ?: s.basePreview ?: image.preview
        val sensitivity = s.spotSensitivity
        _state.update { it.copy(findingDistractions = Distraction.DUST, selectedSpot = null) }
        viewModelScope.launch {
            val spots = withContext(Dispatchers.Default) {
                val w = bitmap.width
                val h = bitmap.height
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                val existing = s.edit.retouch
                Distractions.dust(Distractions.luminance(pixels), w, h, sensitivity, room, pixels)
                    .filter { speck -> existing.none { covers(it, speck.x, speck.y, w, h) } }
                    .map { speck ->
                        val (sx, sy) = spotSource(pixels, w, h, speck.x, speck.y, speck.radius, RetouchType.HEAL)
                        RetouchSpot(RetouchType.HEAL, speck.x, speck.y, sx, sy, speck.radius)
                    }
            }
            _state.update { it.copy(findingDistractions = null) }
            if (_state.value.image !== image) return@launch
            if (spots.isEmpty()) {
                _state.update { it.copy(message = Message.DUST_NOT_FOUND) }
                return@launch
            }
            updateLive { it.copy(retouch = (it.retouch + spots).take(Retouch.MAX_SPOTS)) }
            commit()
        }
    }

    /**
     * Finds blemishes (spots, pimples, small dark marks) on the skin of the people in the photo
     * and heals each with nearby skin: the people model of the masks pack finds the face and body
     * skin, the face landmarks the eyes, brows and lips to stay away from, and [Blemishes.find]
     * looks on the retouched preview, as faint as [EditorUiState.spotSensitivity] allows. Each
     * blemish is its own healing spot, so one to keep (a beauty mark) can be deleted.
     */
    fun removeBlemishes() {
        val s = _state.value
        val image = s.image ?: return
        if (s.findingDistractions != null) return
        val room = Retouch.MAX_SPOTS - s.edit.retouch.size
        if (room <= 0) return
        val bitmap = s.retouchedPreview ?: s.basePreview ?: image.preview
        val sensitivity = s.spotSensitivity
        _state.update { it.copy(findingDistractions = Distraction.BLEMISHES, selectedSpot = null) }
        viewModelScope.launch {
            val found = withContext(Dispatchers.Default) {
                runCatching {
                    val regions = setOf(
                        SceneRegion.FACE_SKIN, SceneRegion.BODY_SKIN, SceneRegion.EYES, SceneRegion.EYEBROWS, SceneRegion.LIPS,
                    )
                    val masks = SceneSegmenter.segment(getApplication(), image.preview, image.base, regions)
                    // Blemishes are a few pixels wide even on a smaller copy, and it keeps the work light.
                    val scale = minOf(1.0, BLEMISH_LONG_EDGE / maxOf(bitmap.width, bitmap.height).toDouble())
                    val w = maxOf(1, (bitmap.width * scale).roundToInt())
                    val h = maxOf(1, (bitmap.height * scale).roundToInt())
                    val small = if (scale < 1.0) Bitmap.createScaledBitmap(bitmap, w, h, true) else bitmap
                    val pixels = IntArray(w * h)
                    try {
                        small.getPixels(pixels, 0, w, 0, 0, w, h)
                    } finally {
                        if (small !== bitmap) small.recycle()
                    }
                    fun mask(region: SceneRegion) = masks[region]?.resizedTo(w, h)?.data
                    val features = listOfNotNull(mask(SceneRegion.EYES), mask(SceneRegion.EYEBROWS), mask(SceneRegion.LIPS))
                    val grow = (maxOf(w, h) * Blemishes.FEATURE_MARGIN).roundToInt()
                    val skin = Blemishes.skin(mask(SceneRegion.FACE_SKIN), mask(SceneRegion.BODY_SKIN), features, w, h, grow)
                    if (skin.none { (it.toInt() and 0xFF) >= Blemishes.SKIN }) return@runCatching null
                    val existing = s.edit.retouch
                    val long = maxOf(w, h).toDouble()
                    Blemishes.find(pixels, skin, w, h, sensitivity, room)
                        .filter { speck -> existing.none { covers(it, speck.x, speck.y, w, h) } }
                        .map { speck ->
                            val r = speck.radius * long
                            val (sx, sy) = Retouch.findSource(
                                w, h, speck.x * w.toDouble(), speck.y * h.toDouble(), r, true,
                                accept = { x, y -> Blemishes.onSkin(skin, w, h, x, y, r) },
                            ) { px, py -> rgbAt(pixels[py * w + px]) }
                            RetouchSpot(RetouchType.HEAL, speck.x, speck.y, (sx / w).toFloat(), (sy / h).toFloat(), speck.radius)
                        }
                }.onFailure { if (it !is SceneSegmenter.MissingPack) Log.e(TAG, "Cannot find blemishes", it) }
            }
            _state.update { it.copy(findingDistractions = null) }
            if (_state.value.image !== image) return@launch
            if (found.isFailure) {
                val missing = found.exceptionOrNull() is SceneSegmenter.MissingPack
                _state.update { it.copy(message = if (missing) Message.MASKS_PACK_MISSING else Message.DISTRACTIONS_FAILED) }
                return@launch
            }
            val spots = found.getOrNull()
            if (spots == null) {
                _state.update { it.copy(message = Message.SKIN_NOT_FOUND) }
                return@launch
            }
            if (spots.isEmpty()) {
                _state.update { it.copy(message = Message.BLEMISHES_NOT_FOUND) }
                return@launch
            }
            updateLive { it.copy(retouch = (it.retouch + spots).take(Retouch.MAX_SPOTS)) }
            commit()
        }
    }

    /** Whether [spot]'s circle covers source-normalized ([x], [y]) of a [w] x [h] picture. */
    private fun covers(spot: RetouchSpot, x: Float, y: Float, w: Int, h: Int): Boolean {
        val long = maxOf(w, h).toFloat()
        val dx = (spot.x - x) * w / long
        val dy = (spot.y - y) * h / long
        return dx * dx + dy * dy <= spot.radius * spot.radius
    }

    /**
     * Keeps [EditorUiState.spotView] in step with the retouched preview while the spot view
     * is on, so a speck disappears from it once healed.
     */
    private fun watchSpotView() {
        viewModelScope.launch {
            _state.map { s ->
                val on = s.showSpots && s.retouchMode && s.tool == ToolGroup.LOCAL
                if (on) Pair(s.retouchedPreview ?: s.basePreview, s.spotSensitivity) else null
            }.distinctUntilChanged().collectLatest { wanted ->
                val bitmap = wanted?.first
                val level = wanted?.second ?: 0f
                if (bitmap == null) {
                    _state.update { it.copy(spotView = null) }
                    return@collectLatest
                }
                // While the slider moves, draw only once it rests for a moment.
                delay(SPOT_VIEW_DELAY_MS)
                val view = withContext(Dispatchers.Default) {
                    val w = bitmap.width
                    val h = bitmap.height
                    val pixels = IntArray(w * h)
                    bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
                    val on = Distractions.spotView(Distractions.luminance(pixels), w, h, level)
                    for (i in pixels.indices) pixels[i] = if (on[i].toInt() != 0) -1 else 0xFF000000.toInt()
                    Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                }
                _state.update { it.copy(spotView = view) }
            }
        }
    }

    /**
     * Keeps [EditorUiState.denoisedPreview] in step with the AI noise reduction. The model runs
     * once per preview, the first time the strength is above 0, and is not stopped by the slider
     * moving; a new strength only blends the result with the preview again. It runs on a smaller
     * copy of the preview (AiDenoiser.denoisePreview), or, for a small photo or one whose
     * full-size result is on disk already, on the blocks an export uses (sharedDenoiseFolder),
     * so the export reads them instead of running the model a second time.
     */
    private fun watchDenoise() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            ModelPacks.state.collect { installed ->
                val available = installed?.contains(ModelPack.DENOISE.id) == true && AiDenoiser.available
                val masks = installed?.contains(ModelPack.MASKS.id) == true
                val depth = installed?.contains(ModelPack.DEPTH.id) == true
                _state.update { it.copy(denoiseAvailable = available, masksPack = masks, depthPack = depth) }
            }
        }
        viewModelScope.launch(Dispatchers.IO) { ModelPacks.installed(app) }
        viewModelScope.launch {
            _state.map { s -> s.image?.preview?.takeIf { s.denoiseAvailable && s.edit.adjustments.aiDenoise > 0f } }
                .distinctUntilChanged()
                .collectLatest { preview ->
                    if (preview == null) {
                        // A cached result for an earlier photo only takes memory.
                        _state.update { s -> if (s.denoised != null && s.denoised.of !== s.image?.preview) s.copy(denoised = null) else s }
                        return@collectLatest
                    }
                    if (_state.value.denoised?.of === preview) return@collectLatest
                    val image = _state.value.image?.takeIf { it.preview === preview }
                    _state.update { it.copy(denoiseProgress = 0f) }
                    val full = try {
                        withContext(Dispatchers.Default) {
                            val job = coroutineContext[Job]
                            val step = AiDenoiser.Progress { done, total ->
                                _state.update { it.copy(denoiseProgress = if (total > 0) done / total.toFloat() else 1f) }
                                job?.isActive != false
                            }
                            val shared = image?.let { sharedDenoiseFolder(app, it) }
                            if (image != null && shared != null) {
                                AiDenoiseSource(app, RegionSource.open(app, image.uri), 1f, shared).use { it.preview(preview, step) }
                            } else {
                                AiDenoiser.denoisePreview(app, preview, step)
                            }
                        }
                    } catch (e: AiDenoiser.NotEnoughMemory) {
                        Log.e(TAG, "Cannot reduce noise", e)
                        _state.update { it.copy(message = Message.DENOISE_MEMORY) }
                        null
                    } catch (e: OutOfMemoryError) {
                        Log.e(TAG, "Cannot reduce noise", e)
                        _state.update { it.copy(message = Message.DENOISE_MEMORY) }
                        null
                    } catch (e: IOException) {
                        Log.e(TAG, "Cannot reduce noise", e)
                        _state.update { it.copy(message = Message.DENOISE_FAILED) }
                        null
                    } finally {
                        _state.update { it.copy(denoiseProgress = null) }
                    }
                    if (full != null) {
                        _state.update { if (it.image?.preview === preview) it.copy(denoised = DenoisedPreview(preview, full)) else it }
                    }
                }
        }
        viewModelScope.launch {
            _state.map { s ->
                val amount = s.edit.adjustments.aiDenoise.takeIf { s.denoiseAvailable } ?: 0f
                Pair(s.denoised?.takeIf { it.of === s.image?.preview && amount > 0f }, amount)
            }.distinctUntilChanged().collectLatest { (denoised, amount) ->
                if (denoised == null) {
                    _state.update { it.copy(denoisedPreview = null) }
                    return@collectLatest
                }
                // While the slider moves, blend only once it rests for a moment.
                delay(DENOISE_BLEND_DELAY_MS)
                val blended = withContext(Dispatchers.Default) { AiDenoiser.blend(denoised.of, denoised.full, amount) }
                _state.update { if (it.image?.preview === denoised.of) it.copy(denoisedPreview = blended) else it }
            }
        }
    }

    /**
     * Keeps [EditorUiState.styledPreview] in step with the artistic style. The style is worked out
     * once per preview and style (for the filters, per position of their sliders), on the
     * preview without its AI noise reduction, as the export works it out on the photo; a new
     * strength, or the noise reduction, only applies its maps to the preview again.
     */
    private fun watchStyle() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            ModelPacks.state.collect { installed ->
                _state.update {
                    it.copy(
                        stylesPack = installed?.contains(ModelPack.STYLES.id) == true && AiStylizer.available,
                        facesPack = installed?.contains(ModelPack.FACES.id) == true,
                    )
                }
            }
        }
        viewModelScope.launch {
            _state.map { s ->
                val key = StyleKey.of(s.edit.adjustments)?.takeIf { !it.style.needsPack || s.stylesPack }
                val image = s.image
                if (key == null || image == null) null else Triple(image, key, s.facesPack)
            }.distinctUntilChanged().collectLatest { wanted ->
                if (wanted == null) {
                    _state.update { it.copy(styled = null, styleProgress = null) }
                    return@collectLatest
                }
                val (image, key, faces) = wanted
                val current = _state.value.styled
                // The faces pack only changes the cartoons: a new one draws their faces again.
                val sameFaces = key.style.kind != ArtStyle.Kind.CARTOON || current?.faces == faces
                if (current != null && current.of === image.preview && current.key == key && sameFaces) return@collectLatest
                // The sliders of the filters move it often: work only once they rest for a moment.
                if (current?.key?.style == key.style) delay(STYLE_DELAY_MS)
                _state.update { it.copy(styleProgress = 0f) }
                val maps = try {
                    withContext(Dispatchers.Default) {
                        val job = coroutineContext[Job]
                        val work = AiStylizer.workCopy(image.preview, key.style)
                        try {
                            val styled = AiStylizer.stylize(app, work, key.style, image.base, key.a, key.b, key.code) { done, total ->
                                _state.update { it.copy(styleProgress = if (total > 0) done / total.toFloat() else 1f) }
                                job?.isActive != false
                            }
                            styled?.let {
                                try {
                                    AiStylizer.maps(work, it, key.style)
                                } finally {
                                    it.recycle()
                                }
                            }
                        } finally {
                            work.recycle()
                        }
                    }
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "Cannot apply the style", e)
                    _state.update { it.copy(message = Message.STYLE_MEMORY, styledPreview = null) }
                    null
                } catch (e: IOException) {
                    Log.e(TAG, "Cannot apply the style", e)
                    _state.update { it.copy(message = Message.STYLE_FAILED, styledPreview = null) }
                    null
                } finally {
                    _state.update { it.copy(styleProgress = null) }
                }
                if (maps != null) {
                    _state.update { if (it.image === image) it.copy(styled = StyledPreview(image.preview, key, maps, faces)) else it }
                }
            }
        }
        viewModelScope.launch {
            _state.map { s ->
                val a = s.edit.adjustments
                val styled = s.styled?.takeIf { it.of === s.image?.preview && it.key == StyleKey.of(a) && a.artStyleAmount > 0f }
                // A style is chosen but its maps are still being worked out: the preview keeps the
                // last one meanwhile, rather than flashing the photo without a style.
                val key = StyleKey.of(a)
                val pending = styled == null && key != null && a.artStyleAmount > 0f && (!key.style.needsPack || s.stylesPack)
                Pair(Triple(styled, s.denoisedPreview ?: s.image?.preview, a.artStyleAmount), pending)
            }.distinctUntilChanged().collectLatest { (wanted, pending) ->
                val (styled, base, amount) = wanted
                if (pending) return@collectLatest
                if (styled == null || base == null) {
                    _state.update { it.copy(styledPreview = null) }
                    return@collectLatest
                }
                delay(DENOISE_BLEND_DELAY_MS)
                val out = try {
                    withContext(Dispatchers.Default) {
                        base.copy(base.config!!, true).also {
                            AiStylizer.apply(styled.maps, it, Rect(0, 0, base.width, base.height), base.width, base.height, amount)
                        }
                    }
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "Cannot apply the style", e)
                    _state.update { it.copy(message = Message.STYLE_MEMORY) }
                    null
                } catch (e: IOException) {
                    Log.e(TAG, "Cannot apply the style", e)
                    _state.update { it.copy(message = Message.STYLE_FAILED) }
                    null
                }
                _state.update { if (it.styled === styled) it.copy(styledPreview = out) else it }
            }
        }
    }

    /** Chooses the artistic style, or none with null. */
    fun setArtStyle(style: ArtStyle?) {
        updateLive { e ->
            val a = e.adjustments
            e.copy(adjustments = a.copy(
                artStyle = style?.id ?: "",
                artStyleAmount = 1f,
                artStyleA = style?.defaultA?.takeIf { !it.isNaN() } ?: a.artStyleA,
                artStyleB = style?.defaultB?.takeIf { !it.isNaN() } ?: a.artStyleB,
            ))
        }
        commit()
    }

    /**
     * Chooses the style of the picture at [uri] ([ArtStyle.FROM_IMAGE]): its code is worked out
     * once and kept in the edit, not the picture.
     */
    fun setArtStyleImage(uri: Uri) {
        val app = getApplication<Application>()
        _state.update { it.copy(styleProgress = 0f) }
        viewModelScope.launch {
            val code = try {
                withContext(Dispatchers.Default) { ArtStyle.encodeCode(AiStylizer.styleCode(app, uri)) }
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Cannot read the style of the picture", e)
                _state.update { it.copy(message = Message.STYLE_MEMORY) }
                null
            } catch (e: IOException) {
                Log.e(TAG, "Cannot read the style of the picture", e)
                _state.update { it.copy(message = Message.STYLE_FAILED) }
                null
            } catch (e: SecurityException) {
                Log.e(TAG, "Cannot read the style of the picture", e)
                _state.update { it.copy(message = Message.STYLE_FAILED) }
                null
            } finally {
                _state.update { it.copy(styleProgress = null) }
            }
            if (code == null) return@launch
            updateLive { e ->
                e.copy(adjustments = e.adjustments.copy(artStyle = ArtStyle.FROM_IMAGE.id, artStyleAmount = 1f, artStyleCode = code))
            }
            commit()
        }
    }

    /** Live update of the style's strength; [commit] when the slider is released. */
    fun setArtStyleAmount(amount: Float) = updateLive { e ->
        e.copy(adjustments = e.adjustments.copy(artStyleAmount = amount.coerceIn(0f, 1f)))
    }

    /** Live update of the two sliders of a filter style; [commit] when the slider is released. */
    fun setArtStyleOptions(first: Float? = null, second: Float? = null) = updateLive { e ->
        val a = e.adjustments
        e.copy(adjustments = a.copy(
            artStyleA = (first ?: a.artStyleA).coerceIn(0f, 1f),
            artStyleB = (second ?: a.artStyleB).coerceIn(0f, 1f),
        ))
    }

    /**
     * The disk cache to work out the denoised preview of [image] in, when the preview takes its
     * noise reduction from the photo's full-size blocks, the ones an export uses (see
     * AiDenoiseSource.preview): when they are all there already, so the model need not run, or
     * when the photo is small enough that doing them all costs little more than the smaller
     * copy, so the first export finds them done. Null for the smaller copy.
     */
    private fun sharedDenoiseFolder(app: Application, image: LoadedImage): File? {
        val folder = DenoiseCache.folder(app, image.uri) ?: return null
        val w = image.sourceWidth
        val h = image.sourceHeight
        if (DenoiseBlocks.allStored(folder, w, h)) return folder
        return folder.takeIf { DenoiseBlocks.sharePreview(w, h, AiDenoiser.previewTiles(image.preview)) }
    }

    /** Keeps [EditorUiState.retouchedPreview] in step with the spots, reusing unchanged ones. */
    private fun watchRetouch() {
        val patches = java.util.concurrent.ConcurrentHashMap<RetouchSpot, Retoucher.Patch>()
        var patchesFor: Bitmap? = null
        val inpaint = ObjectRemover.with(getApplication())
        viewModelScope.launch {
            _state.map { it.basePreview to it.edit.retouch }.distinctUntilChanged().collectLatest { (preview, spots) ->
                if (preview == null || spots.isEmpty()) {
                    _state.update { it.copy(retouchedPreview = null) }
                    return@collectLatest
                }
                if (patchesFor !== preview) {
                    patches.clear()
                    patchesFor = preview
                }
                val removing = spots.any { it.type == RetouchType.REMOVE && !patches.containsKey(it) }
                if (removing) _state.update { it.copy(removing = true) }
                val result = try {
                    withContext(Dispatchers.Default) {
                        val w = preview.width
                        val h = preview.height
                        val copy = preview.copy(Bitmap.Config.ARGB_8888, true)
                        Retoucher.apply(copy, Rect(0, 0, w, h), 1, w, h, spots, patches, inpaint) { r, _ ->
                            val part = Bitmap.createBitmap(preview, r.left, r.top, r.width(), r.height())
                            if (part === preview) preview.copy(Bitmap.Config.ARGB_8888, false) else part
                        }
                        patches.keys.retainAll(spots.toSet())
                        copy
                    }
                } catch (e: IOException) {
                    // Only the inpainting model can fail here: the photo is shown without the removals.
                    Log.e(TAG, "Cannot remove objects", e)
                    _state.update { it.copy(message = Message.REMOVE_FAILED) }
                    withContext(Dispatchers.Default) {
                        val w = preview.width
                        val h = preview.height
                        val copy = preview.copy(Bitmap.Config.ARGB_8888, true)
                        Retoucher.apply(copy, Rect(0, 0, w, h), 1, w, h, spots, patches) { r, _ ->
                            val part = Bitmap.createBitmap(preview, r.left, r.top, r.width(), r.height())
                            if (part === preview) preview.copy(Bitmap.Config.ARGB_8888, false) else part
                        }
                        copy
                    }
                } catch (e: OutOfMemoryError) {
                    Log.e(TAG, "Out of memory retouching the preview", e)
                    _state.update { it.copy(message = Message.OUT_OF_MEMORY) }
                    null
                } finally {
                    if (removing) _state.update { it.copy(removing = false) }
                }
                _state.update { if (it.basePreview === preview) it.copy(retouchedPreview = result) else it }
            }
        }
    }

    /**
     * Looks at the photo for the recommended presets once the Looks tab shows it: once per
     * preview. A sky found here is kept for a sky mask added later.
     */
    private fun watchSuggestions() {
        viewModelScope.launch {
            _state.map { s -> s.image?.preview?.takeIf { s.tool == ToolGroup.LOOK || s.assistantOpen } }
                .distinctUntilChanged()
                .collectLatest { preview ->
                    val s = _state.value
                    val image = s.image ?: return@collectLatest
                    if (preview == null || (suggestionsFor === preview && s.suggestions != null && s.facts != null)) return@collectLatest
                    suggestionsFor = null
                    _state.update { it.copy(analyzing = true, suggestions = null) }
                    val known = s.subjects.sky?.takeIf { skyFor === preview }
                    val traits = withContext(Dispatchers.Default) {
                        runCatching {
                            PhotoAnalyzer.analyze(getApplication(), preview, image.base, known) { sky ->
                                _state.update { st ->
                                    if (st.image?.preview !== preview || (skyFor === preview && st.subjects.sky != null)) {
                                        st
                                    } else {
                                        skyFor = preview
                                        st.copy(subjects = st.subjects.copy(sky = sky))
                                    }
                                }
                            }
                        }.onFailure { Log.w(TAG, "Cannot look at the photo for recommendations", it) }.getOrNull()
                    }
                    val tilt = withContext(Dispatchers.Default) {
                        runCatching {
                            val (lum, w, h) = luminance(preview, 640)
                            Horizon.straightenAngle(lum, w, h)
                        }.getOrNull()
                    }
                    val iso = withContext(Dispatchers.IO) { readIso(image.uri) }
                    val wbFix = withContext(Dispatchers.Default) { whiteBalanceFix(image) }
                    if (_state.value.image?.preview !== preview) return@collectLatest
                    suggestionsFor = preview
                    _state.update {
                        it.copy(
                            analyzing = false,
                            suggestions = PresetAdvisor.suggest(traits ?: PhotoTraits(), it.masksPack),
                            facts = PhotoFacts(
                                traits = traits ?: PhotoTraits(),
                                tilt = tilt,
                                iso = iso,
                                lensProfile = image.lens != null,
                                denoiseAvailable = it.denoiseAvailable,
                                subjectAvailable = SubjectSegmenter.available,
                                whiteBalanceFix = wbFix,
                            ),
                        )
                    }
                }
        }
    }

    /** Sky is detected once per preview and shared unchanged with the export. */
    private fun watchSky() {
        viewModelScope.launch {
            _state.map { s -> s.image?.preview?.takeIf { s.edit.masks.any { it.mask.selections().any { m -> m.type == MaskType.SKY } } } }
                .distinctUntilChanged()
                .collectLatest { preview ->
                    val image = _state.value.image ?: return@collectLatest
                    if (preview == null || (skyFor === preview && _state.value.subjects.sky != null)) {
                        _state.update { it.copy(findingSky = false) }
                        return@collectLatest
                    }
                    _state.update { it.copy(findingSky = true) }
                    val sky = withContext(Dispatchers.Default) {
                        runCatching { SkySelector.select(getApplication(), preview, image.base) }
                            .onFailure { Log.e(TAG, "Cannot select the sky", it) }
                            .getOrNull()
                    }
                    if (_state.value.image?.preview !== preview) return@collectLatest
                    skyFor = preview
                    _state.update {
                        it.copy(
                            subjects = it.subjects.copy(sky = sky),
                            findingSky = false,
                            message = when {
                                sky == null -> Message.SKY_FAILED
                                sky.data.none { value -> value.toInt() != 0 } -> Message.SKY_NOT_FOUND
                                else -> it.message
                            },
                        )
                    }
                }
        }
    }

    /**
     * Finds the parts of people and landscape that the masks select, in the preview, with the
     * masks pack: each region once per preview, kept while some mask selects it.
     */
    private fun watchRegions() {
        viewModelScope.launch {
            _state.map { s ->
                val wanted = s.edit.masks.flatMap { it.mask.selections() }.mapNotNull { it.sceneRegion }.toSet()
                s.image?.preview?.takeIf { wanted.isNotEmpty() }?.let { it to wanted }
            }
                .distinctUntilChanged()
                .collectLatest { wanted ->
                    val image = _state.value.image ?: return@collectLatest
                    val (preview, regions) = wanted ?: run {
                        _state.update { it.copy(findingRegions = false) }
                        return@collectLatest
                    }
                    val known = if (regionsFor === preview) _state.value.subjects.regions.filterKeys { it in regions } else emptyMap()
                    val missing = regions - known.keys
                    if (missing.isEmpty()) {
                        _state.update { it.copy(findingRegions = false, subjects = it.subjects.copy(regions = known)) }
                        return@collectLatest
                    }
                    _state.update { it.copy(findingRegions = true) }
                    val found = withContext(Dispatchers.Default) {
                        runCatching { SceneSegmenter.segment(getApplication(), preview, image.base, missing) }
                            .onFailure { if (it !is SceneSegmenter.MissingPack) Log.e(TAG, "Cannot find the parts of the photo", it) }
                    }
                    if (_state.value.image?.preview !== preview) return@collectLatest
                    regionsFor = preview
                    val result = found.getOrNull()
                    _state.update {
                        it.copy(
                            subjects = it.subjects.copy(regions = known + result.orEmpty()),
                            findingRegions = false,
                            message = when {
                                found.exceptionOrNull() is SceneSegmenter.MissingPack -> Message.MASKS_PACK_MISSING
                                result == null -> Message.REGION_FAILED
                                result.values.any { m -> m.data.none { v -> v.toInt() != 0 } } -> Message.REGION_NOT_FOUND
                                else -> it.message
                            },
                        )
                    }
                }
        }
    }

    /**
     * Estimates the depth of the preview, with the depth pack, whenever some mask needs it and
     * it is not known for this preview yet. It is estimated once per photo and kept.
     */
    private fun watchDepth() {
        viewModelScope.launch {
            _state.map { s ->
                s.image?.preview?.takeIf {
                    ShaderParams.usesDepth(s.edit.adjustments) ||
                        s.edit.masks.any { it.mask.selections().any { m -> m.type == MaskType.DEPTH } }
                }
            }
                .distinctUntilChanged()
                .collectLatest { preview ->
                    val image = _state.value.image ?: return@collectLatest
                    if (preview == null || (depthFor === preview && _state.value.subjects.depth != null)) {
                        _state.update { it.copy(findingDepth = false) }
                        return@collectLatest
                    }
                    _state.update { it.copy(findingDepth = true) }
                    val found = withContext(Dispatchers.Default) {
                        runCatching { DepthEstimator.estimate(getApplication(), preview, image.base) }
                            .onFailure { if (it !is DepthEstimator.MissingPack) Log.e(TAG, "Cannot estimate the depth", it) }
                    }
                    if (_state.value.image?.preview !== preview) return@collectLatest
                    depthFor = preview
                    val depth = found.getOrNull()
                    _state.update {
                        it.copy(
                            subjects = it.subjects.copy(depth = depth),
                            findingDepth = false,
                            message = when {
                                found.exceptionOrNull() is DepthEstimator.MissingPack -> Message.DEPTH_PACK_MISSING
                                depth == null -> Message.DEPTH_FAILED
                                else -> it.message
                            },
                        )
                    }
                    if (depth != null) focusNewDepthBlur(preview, image.base, depth)
                }
        }
    }

    /**
     * Once the depth is known, a lens blur by depth that was never focused focuses on the main
     * subject, found for it if needed: what a portrait wants sharp. Where it focused is kept
     * in the mask's points, so the focus chosen is never moved again by itself.
     */
    private suspend fun focusNewDepthBlur(preview: Bitmap, base: BaseOrientation, depth: DepthMap) {
        fun unfocused() = _state.value.edit.masks.indexOfFirst { it.isDepthBlur && it.mask.points.isEmpty() }
        if (unfocused() < 0) return
        val subject = _state.value.subjects.main?.takeIf { subjectFor === preview } ?: withContext(Dispatchers.Default) {
            runCatching { SubjectSegmenter.segment(getApplication(), preview, base) }.getOrNull()
        }?.also { found ->
            if (_state.value.image?.preview !== preview) return
            subjectFor = preview
            _state.update { it.copy(subjects = it.subjects.copy(main = found)) }
        } ?: return
        val focus = subjectFocus(depth, subject) ?: return
        val index = unfocused()
        if (index < 0) return
        updateLive { e ->
            e.copy(masks = e.masks.mapIndexed { i, l ->
                if (i != index) l else l.copy(mask = l.mask.copy(depth = l.mask.depth.focusedOn(focus.depth), points = listOf(focus.x, focus.y)))
            })
        }
        commit()
    }

    /**
     * Finds the subject in the preview whenever the edit has a subject mask and the subject
     * of this photo is not known yet. It is found once per photo and kept while it is open.
     */
    private fun watchSubject() {
        viewModelScope.launch {
            _state.map { s -> s.image?.preview?.takeIf { s.edit.masks.any { it.mask.selections().any { m -> m.type == MaskType.SUBJECT && m.points.isEmpty() } } } }
                .distinctUntilChanged()
                .collectLatest { preview ->
                    val image = _state.value.image ?: return@collectLatest
                    if (preview == null || _state.value.subjects.main?.let { subjectFor === preview } == true) {
                        _state.update { it.copy(findingSubject = false) }
                        return@collectLatest
                    }
                    _state.update { it.copy(findingSubject = true) }
                    val subject = withContext(Dispatchers.Default) {
                        runCatching { SubjectSegmenter.segment(getApplication(), preview, image.base) }
                            .onFailure { Log.e(TAG, "Cannot find the subject", it) }
                            .getOrNull()
                    }
                    if (_state.value.image?.preview !== preview) return@collectLatest
                    subjectFor = preview
                    _state.update {
                        it.copy(
                            subjects = it.subjects.copy(main = subject),
                            findingSubject = false,
                            message = if (subject == null) Message.SUBJECT_FAILED else it.message,
                        )
                    }
                }
        }
    }

    /**
     * What was found in [preview] for the subject masks of [edit], if it covers them all; the
     * export uses it so it cuts out what the screen showed.
     */
    private fun previewSubjects(edit: EditState, preview: Bitmap): Subjects? {
        val subjects = _state.value.subjects
        val masks = edit.masks.filter { it.enabled }.flatMap { it.mask.selections() }.filter { it.type == MaskType.SUBJECT }
        val main = masks.none { it.points.isEmpty() } || (subjects.main != null && subjectFor === preview)
        val objects = masks.all { it.points.isEmpty() || it.points in subjects.objects } &&
            (masks.all { it.points.isEmpty() } || objectsFor === preview)
        val sky = edit.masks.filter { it.enabled }.none { it.mask.selections().any { m -> m.type == MaskType.SKY } } || (subjects.sky != null && skyFor === preview)
        val wantedRegions = SceneSegmenter.regionsOf(edit)
        val regions = wantedRegions.isEmpty() || (regionsFor === preview && wantedRegions.all { it in subjects.regions })
        val depth = !DepthEstimator.needed(edit) || (subjects.depth != null && depthFor === preview)
        return subjects.takeIf { main && objects && sky && regions && depth }
    }

    /**
     * Selects the objects tapped on subject masks in the preview, one set of points at a
     * time, whenever the points change. The model reads the preview once; each selection after
     * that is quick. Selections no mask uses any more are dropped.
     */
    private fun watchObjects() {
        viewModelScope.launch {
            _state.map { s ->
                val points = s.edit.masks.flatMap { it.mask.selections() }.filter { it.type == MaskType.SUBJECT && it.points.isNotEmpty() }
                    .map { it.points }.distinct()
                s.image?.preview?.takeIf { points.isNotEmpty() }?.let { it to points }
            }
                .distinctUntilChanged()
                .collectLatest { wanted ->
                    val image = _state.value.image ?: return@collectLatest
                    val (preview, points) = wanted ?: run {
                        _state.update { it.copy(subjects = it.subjects.copy(objects = emptyMap()), selectingObject = false) }
                        return@collectLatest
                    }
                    if (objectsFor !== preview) {
                        objectsFor = preview
                        _state.update { it.copy(subjects = it.subjects.copy(objects = emptyMap())) }
                    }
                    for (p in points) {
                        if (p in _state.value.subjects.objects) continue
                        _state.update { it.copy(selectingObject = true) }
                        val selected = withContext(Dispatchers.Default) {
                            runCatching { ObjectSelector.select(getApplication(), preview, image.base, p) }
                                .onFailure { Log.e(TAG, "Cannot select the object", it) }
                                .getOrNull()
                        }
                        if (_state.value.image?.preview !== preview) return@collectLatest
                        if (selected == null) {
                            _state.update { it.copy(selectingObject = false, message = Message.SUBJECT_FAILED) }
                            return@collectLatest
                        }
                        _state.update { it.copy(subjects = it.subjects.copy(objects = it.subjects.objects + (p to selected))) }
                    }
                    _state.update { s ->
                        val kept = s.subjects.objects.filterKeys { it in points }
                        s.copy(subjects = s.subjects.copy(objects = kept), selectingObject = false)
                    }
                }
        }
    }

    // --- Frame and text ------------------------------------------------------------------------

    fun setEffectsMode(mode: Int) = _state.update { it.copy(effectsMode = mode) }

    /** Live frame change; [commit] when a slider is released. */
    fun setFrame(frame: Frame) = updateLive { it.copy(frame = frame) }

    /** Adds [text] and selects it: on a polaroid's bottom border if it has no caption yet, else in the middle. */
    fun addText(text: String) {
        val e = _state.value.edit
        if (text.isBlank() || e.texts.size >= TextItem.MAX_ITEMS) return
        val image = mapper()?.outputSize
        // Each new text a little lower than the last, so they do not land on top of each other.
        var item = TextItem(text.trim(), y = 0.5f + 0.08f * (e.texts.size % 4))
        if (image != null && e.frame.style == FrameStyle.POLAROID && e.texts.isEmpty()) {
            val layout = e.frame.layout(image)
            val bottomTop = layout.imageTop + image.height
            val y = (bottomTop + layout.size.height) / 2f / layout.size.height
            // A caption on the polaroid's bottom border: dark on a light border, white on a dark one.
            val c = e.frame.color
            val light = 0.299 * (c shr 16 and 0xFF) + 0.587 * (c shr 8 and 0xFF) + 0.114 * (c and 0xFF) > 140
            item = item.copy(y = y, color = if (light) 0xFF333333.toInt() else Frame.WHITE, shadow = false)
        }
        updateLive { it.copy(texts = it.texts + item) }
        _state.update { it.copy(selectedText = it.edit.texts.lastIndex) }
        commit()
    }

    fun selectText(index: Int?) = _state.update { it.copy(selectedText = index) }

    /** Live change of the selected text; [commit] when done. */
    fun setText(item: TextItem) {
        val index = _state.value.activeText ?: return
        updateLive { e -> e.copy(texts = e.texts.mapIndexed { i, old -> if (i == index) item else old }) }
    }

    fun deleteText(index: Int) {
        if (index !in _state.value.edit.texts.indices) return
        updateLive { e -> e.copy(texts = e.texts.filterIndexed { i, _ -> i != index }) }
        _state.update { it.copy(selectedText = null) }
        commit()
    }

    /** Adds a shape of [type] in the middle of the output and selects it; each one a bit lower. */
    fun addShape(type: ShapeType) {
        val e = _state.value.edit
        if (e.shapes.size >= ShapeItem.MAX_ITEMS) return
        val dy = 0.06f * (e.shapes.size % 4)
        val shape = when (type) {
            // Lines and arrows lie flat; boxes keep the photo's proportions.
            ShapeType.LINE, ShapeType.ARROW -> ShapeItem(type, 0.3f, 0.5f + dy, 0.7f, 0.5f + dy)
            else -> ShapeItem(type, 0.35f, 0.35f + dy, 0.65f, 0.65f + dy)
        }
        updateLive { it.copy(shapes = it.shapes + shape) }
        _state.update { it.copy(selectedShape = it.edit.shapes.lastIndex) }
        commit()
    }

    fun selectShape(index: Int?) = _state.update { it.copy(selectedShape = index) }

    /** Live change of the selected shape; [commit] when done. */
    fun setShape(shape: ShapeItem) {
        val index = _state.value.activeShape ?: return
        updateLive { e -> e.copy(shapes = e.shapes.mapIndexed { i, old -> if (i == index) shape else old }) }
    }

    fun deleteShape(index: Int) {
        if (index !in _state.value.edit.shapes.indices) return
        updateLive { e -> e.copy(shapes = e.shapes.filterIndexed { i, _ -> i != index }) }
        _state.update { it.copy(selectedShape = null) }
        commit()
    }

    // --- Before / after ----------------------------------------------------------------------

    fun setShowOriginal(show: Boolean) = _state.update { it.copy(showOriginal = show) }

    fun toggleSplit() = _state.update { it.copy(split = if (it.split == null) 0.5f else null) }

    fun setSplit(x: Float) = _state.update { it.copy(split = x.coerceIn(0f, 1f)) }

    fun setLensCorrection(enabled: Boolean) {
        if (_state.value.image?.lens == null) return
        updateLive { it.copy(correctLens = enabled) }
        commit()
    }

    /** Live update of the manual distortion; [commit] when the slider is released. */
    fun setLensDistortion(amount: Float) = updateLive { it.copy(lensDistortion = amount.coerceIn(-1f, 1f)) }

    /** Live update of the manual vignetting; [commit] when the slider is released. */
    fun setLensVignetting(amount: Float) = updateLive { it.copy(lensVignetting = amount.coerceIn(-1f, 1f)) }

    /** Live update of the manual fringe removal; [commit] when the slider is released. */
    fun setDefringe(defringe: Defringe) = updateLive { it.copy(defringe = defringe.sanitized()) }

    fun setRemoveChromaticAberration(enabled: Boolean) {
        updateLive { it.copy(removeChromaticAberration = enabled) }
        commit()
    }

    // --- Geometry ----------------------------------------------------------------------------

    /** Mapper for the preview bitmap and the given geometry; null until an image is loaded. */
    fun mapper(geometry: Geometry = _state.value.edit.geometry, placement: Placement = Placement()): GeometryMapper? {
        val image = _state.value.image ?: return null
        return GeometryMapper(image.preview.width, image.preview.height, image.base, geometry, placement)
    }

    /** Frame size (rotated and straightened, before crop) of the preview. */
    fun frameSize(): PxSize? = mapper()?.let { PxSize(it.frameWidth.toInt(), it.frameHeight.toInt()) }

    fun rotate() = commitGeometry { it.rotatedClockwise() }

    fun flipHorizontal() = commitGeometry { it.flippedHorizontally() }

    fun flipVertical() = commitGeometry { it.flippedVertically() }

    /** Live straighten; the crop shrinks as needed so no empty corners appear. */
    fun setStraighten(degrees: Float) = updateLive { e ->
        val g = e.geometry.copy(straighten = degrees.coerceIn(-45f, 45f))
        val m = mapper(g) ?: return@updateLive e
        e.copy(geometry = g.copy(crop = m.fitCrop(e.geometry.crop)))
    }

    /** Live perspective correction; like straightening, the crop shrinks to keep out empty corners. */
    fun setPerspective(vertical: Float, horizontal: Float) = updateLive { e ->
        val g = e.geometry.copy(vertical = vertical.coerceIn(-1f, 1f), horizontal = horizontal.coerceIn(-1f, 1f))
        val m = mapper(g) ?: return@updateLive e
        e.copy(geometry = g.copy(crop = m.fitCrop(e.geometry.crop)))
    }

    /** Live crop change from the overlay; rejected if it would include empty corners. */
    fun setCrop(crop: CropRect) = updateLive { e ->
        val clamped = GeometryMapper.clampCrop(crop)
        val m = mapper() ?: return@updateLive e
        if (m.isCropValid(clamped)) e.copy(geometry = e.geometry.copy(crop = clamped)) else e
    }

    fun setAspect(aspect: AspectRatio) = commitGeometry { g ->
        val m = mapper(g) ?: return@commitGeometry g
        val ratio = aspectRatioValue(aspect, g)
        val crop = if (ratio == null) g.crop else m.centeredCrop(ratio)
        g.copy(aspect = aspect, crop = crop)
    }

    /** Width / height of an aspect preset in output pixels, or null for free-form. */
    fun aspectRatioValue(aspect: AspectRatio, geometry: Geometry = _state.value.edit.geometry): Float? {
        if (aspect == AspectRatio.FREE) return null
        if (aspect == AspectRatio.ORIGINAL) {
            val m = mapper(geometry.copy(straighten = 0f)) ?: return null
            return (m.frameWidth / m.frameHeight).toFloat()
        }
        val r = aspect.ratio ?: return null
        val m = mapper(geometry) ?: return r
        // Follow the frame's orientation: a portrait frame gets 3:4 instead of 4:3.
        return if (m.frameHeight > m.frameWidth) 1f / r else r
    }

    fun resetGeometry() {
        _state.update { it.copy(quadDraft = null, guidesDraft = null) }
        commitGeometry { Geometry() }
    }

    /** Starts placing the four perspective points, from the current ones if any. */
    fun startQuad() = _state.update { it.copy(quadDraft = it.edit.geometry.quad ?: Quad(), guidesDraft = null) }

    fun setQuadDraft(quad: Quad) = _state.update { it.copy(quadDraft = quad) }

    fun cancelQuad() = _state.update { it.copy(quadDraft = null, guidesDraft = null) }

    /** Straightens what the four points mark; the crop then shrinks to keep out empty corners. */
    fun applyQuad() {
        val quad = _state.value.quadDraft ?: return
        _state.update { it.copy(quadDraft = null, guidesDraft = null) }
        commitGeometry { g -> refit(g.copy(quad = quad, guides = emptyList(), vertical = 0f, horizontal = 0f)) }
    }

    /** Starts drawing the Guided Upright lines, from the current ones if any. */
    fun startGuides() = _state.update { it.copy(guidesDraft = it.edit.geometry.guides, quadDraft = null) }

    fun setGuidesDraft(guides: List<Guide>) =
        _state.update { it.copy(guidesDraft = guides.take(GuidedUpright.MAX_GUIDES)) }

    /** Takes away the line drawn last. */
    fun removeLastGuide() = _state.update { s -> s.copy(guidesDraft = s.guidesDraft?.dropLast(1)) }

    fun cancelGuides() = _state.update { it.copy(guidesDraft = null) }

    /**
     * Makes the drawn lines upright or level, in place of the four points, the keystone sliders
     * and the straightening, which they would otherwise fight; the crop then shrinks to keep out
     * empty corners. Lines that converge too much are refused with a message and kept for editing.
     */
    fun applyGuides() {
        val guides = _state.value.guidesDraft ?: return
        if (guides.isEmpty()) {
            removeGuides()
            return
        }
        val candidate = _state.value.edit.geometry.copy(
            guides = guides, quad = null, vertical = 0f, horizontal = 0f, straighten = 0f,
        )
        if (mapper(candidate)?.hasGuidedCorrection != true) {
            _state.update { it.copy(message = Message.GUIDES_UNUSABLE) }
            return
        }
        _state.update { it.copy(guidesDraft = null) }
        commitGeometry { refit(candidate) }
    }

    fun removeGuides() {
        _state.update { it.copy(guidesDraft = null) }
        commitGeometry { g -> refit(g.copy(guides = emptyList())) }
    }

    /**
     * Live scale, proportions and offset. The crop follows as the largest of its shape on the
     * photo, so making the photo smaller brings back what perspective pushed out of the frame.
     */
    fun setTransform(scale: Float, stretch: Float, offsetX: Float, offsetY: Float) = updateLive { e ->
        val g = e.geometry.copy(
            scale = scale.coerceIn(GeometryMapper.MIN_SCALE, GeometryMapper.MAX_SCALE),
            stretch = stretch.coerceIn(-1f, 1f),
            offsetX = offsetX.coerceIn(-1f, 1f),
            offsetY = offsetY.coerceIn(-1f, 1f),
        )
        val m = mapper(g) ?: return@updateLive e
        val c = e.geometry.crop
        val ratio = aspectRatioValue(g.aspect, g)
            ?: ((c.width * m.frameWidth) / (c.height * m.frameHeight)).toFloat()
        e.copy(geometry = g.copy(crop = m.largestCrop(ratio)))
    }

    fun removeQuad() {
        _state.update { it.copy(quadDraft = null, guidesDraft = null) }
        commitGeometry { g -> refit(g.copy(quad = null)) }
    }

    /**
     * Levels the photo from the lines in it. Found on the preview as stored, before rotation:
     * quarter turns keep a line's tilt, each mirroring reverses it.
     */
    fun autoStraighten() {
        val image = _state.value.image ?: return
        val version = _state.value.version
        viewModelScope.launch {
            val angle = withContext(Dispatchers.Default) {
                val (lum, w, h) = luminance(image.preview, 640)
                Horizon.straightenAngle(lum, w, h)
            }
            if (!isStill(image, version)) return@launch
            if (angle == null) {
                _state.update { it.copy(message = Message.HORIZON_NOT_FOUND) }
                return@launch
            }
            val g = _state.value.edit.geometry
            val mirrored = image.base.mirror xor g.flipH xor g.flipV
            setStraighten(if (mirrored) -angle else angle)
            commit()
        }
    }

    private var uprightJob: Job? = null

    /**
     * Automatic perspective correction: finds the lines that should be vertical (and, for
     * [UprightMode.FULL], horizontal) and sets the four perspective points along them, so the
     * result can still be refined by dragging the points. Replaces straightening, the
     * keystone sliders and the Guided Upright lines, which the points take over.
     */
    fun autoUpright(mode: UprightMode) {
        val image = _state.value.image ?: return
        val version = _state.value.version
        if (uprightJob?.isActive == true) return
        _state.update { it.copy(quadDraft = null, guidesDraft = null) }
        uprightJob = viewModelScope.launch {
            val g = _state.value.edit.geometry
            val result = withContext(Dispatchers.Default) {
                val (lum, w, h) = luminance(image.preview, 1024)
                // Lines are found on the preview as stored and carried into the turned and
                // mirrored frame that the points are given in, before any perspective, straightening
                // or manual transform (scale, proportions and offset stay as the user set them).
                val plain = g.copy(
                    straighten = 0f, vertical = 0f, horizontal = 0f, quad = null, guides = emptyList(),
                    scale = 1f, stretch = 0f, offsetX = 0f, offsetY = 0f, crop = CropRect.FULL,
                )
                val mapper = GeometryMapper(w, h, image.base, plain)
                val toFrame = mapper.sourceToFrame
                val segments = LineSegments.detect(lum, w, h).map {
                    val a = toFrame.apply(it.x1, it.y1)
                    val b = toFrame.apply(it.x2, it.y2)
                    LineSegment(a.x, a.y, b.x, b.y)
                }
                Upright.correct(segments, mapper.frameWidth, mapper.frameHeight, mode)
            }
            if (!isStill(image, version)) return@launch
            when (result) {
                is Upright.Result.Corrected -> commitGeometry { current ->
                    refit(current.copy(quad = result.quad, guides = emptyList(), straighten = 0f, vertical = 0f, horizontal = 0f))
                }
                Upright.Result.AlreadyStraight -> _state.update { it.copy(message = Message.UPRIGHT_ALREADY_STRAIGHT) }
                Upright.Result.NotFound -> _state.update { it.copy(message = Message.UPRIGHT_NOT_FOUND) }
                Upright.Result.TooStrong -> _state.update { it.copy(message = Message.UPRIGHT_TOO_STRONG) }
            }
        }
    }

    /**
     * Whether [version] of [image] is still the one open: what was worked out in the background
     * for a photo must not land on the next one.
     */
    private fun isStill(image: LoadedImage, version: Int) = _state.value.image === image && _state.value.version == version

    /** The crop made as large as the frame allows again, keeping its aspect if one is chosen. */
    private fun refit(g: Geometry): Geometry {
        val m = mapper(g) ?: return g
        val ratio = aspectRatioValue(g.aspect, g)
        return g.copy(crop = m.largestCrop(ratio ?: (m.frameWidth / m.frameHeight).toFloat()))
    }

    /**
     * Luminance of [bitmap] scaled down to about [longEdge] pixels, with its size. Each pixel
     * averages a whole block, so fine detail does not turn into aliasing that blurs the lines.
     */
    private fun luminance(bitmap: Bitmap, longEdge: Int): Triple<FloatArray, Int, Int> {
        val k = maxOf(1, (maxOf(bitmap.width, bitmap.height) + longEdge - 1) / longEdge)
        val w = maxOf(1, bitmap.width / k)
        val h = maxOf(1, bitmap.height / k)
        val lum = FloatArray(w * h)
        val row = IntArray(bitmap.width)
        for (y in 0 until h * k) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            val o = (y / k) * w
            for (x in 0 until w * k) {
                val c = row[x]
                lum[o + x / k] += 0.2126f * ((c shr 16) and 0xFF) + 0.7152f * ((c shr 8) and 0xFF) + 0.0722f * (c and 0xFF)
            }
        }
        val scale = 1f / (255f * k * k)
        for (i in lum.indices) lum[i] *= scale
        return Triple(lum, w, h)
    }

    private fun commitGeometry(transform: (Geometry) -> Geometry) {
        updateLive { it.copy(geometry = transform(it.geometry)) }
        commit()
    }

    // --- Export ------------------------------------------------------------------------------

    fun exportSize(options: ExportOptions): PxSize? {
        val image = _state.value.image ?: return null
        return Exporter.outputSize(
            PxSize(image.sourceWidth, image.sourceHeight), image.base, _state.value.edit, options.maxLongEdge, options.upscale,
        )
    }

    /** Saves where the settings say, or asks for a place through [EditorUiState.askDestination]. */
    fun export(options: ExportOptions) {
        val image = _state.value.image ?: return
        val current = settings.value
        val version = _state.value.version
        val size = exportSize(options)
        viewModelScope.launch {
            val app = getApplication<Application>()
            val (name, uri) = withContext(Dispatchers.IO) {
                val fields = NameFields(
                    image.displayName,
                    taken = Metadata.takenDate(app, image.uri),
                    title = options.iptc.title,
                    width = size?.width ?: 0,
                    height = size?.height ?: 0,
                )
                val fileName = ExportDestination.fileName(image.displayName, current.naming, options, fields)
                    .let { n -> if (version == 1) n else n.substringBeforeLast('.') + "_v$version." + n.substringAfterLast('.') }
                fileName to ExportDestination.create(app, current, fileName, options.format)
            }
            if (uri == null) {
                _state.update { it.copy(askDestination = SaveRequest(options, name)) }
            } else {
                val done = when {
                    ExportDestination.isInDownloads(uri) -> Message.EXPORTED_TO_DOWNLOADS
                    current.saveLocation == SaveLocation.PICTURES -> Message.EXPORTED_TO_PICTURES
                    else -> Message.EXPORTED
                }
                export(uri, options, created = true, done = done)
            }
        }
    }

    fun destinationAsked() = _state.update { it.copy(askDestination = null) }

    fun replayDestinationAsked() = _state.update { it.copy(askReplayDestination = null) }

    /**
     * Makes the video of how the photo was edited (see [EditReplay]) and saves it in
     * Movies/Photograin, or, before Android 10, at [destination], which it asks for first.
     */
    fun makeReplay(destination: Uri? = null) {
        val image = _state.value.image ?: return
        val edit = _state.value.edit
        val stages = EditReplay.stages(edit)
        if (stages.size < 2) {
            _state.update { it.copy(message = Message.REPLAY_NOTHING) }
            return
        }
        val app = getApplication<Application>()
        val name = VideoExporter.fileName()
        val target = destination ?: VideoExporter.createInMovies(app, name)
        if (target == null) {
            _state.update { it.copy(askReplayDestination = name) }
            return
        }
        val lut = _state.value.lut
        val profileLut = _state.value.profileLut
        val work = startExport(Work.Kind.VIDEO)
        viewModelScope.launch {
            val done = withContext(Dispatchers.Default) {
                val pictures = mutableListOf<Bitmap>()
                try {
                    RegionSource.open(app, image.uri).use { source ->
                        val subjects = previewSubjects(edit, image.preview) ?: SubjectSegmenter.forEdit(app, source, image.base, edit)
                        val backdrop = Backdrops.forEdit(app, edit)
                        try {
                            stages.forEachIndexed { i, stage ->
                                pictures += Exporter.render(
                                    source, image.base, stage.edit, lut, EditReplay.LONG_EDGE, ColorProfile.SRGB,
                                    subjects = subjects, opaque = true, inpaint = ObjectRemover.with(app),
                                    lensCorrection = image.lens, backdrop = backdrop, profileLut = profileLut,
                                ) { p -> exportProgress(0.7f * (i + p) / stages.size) }
                            }
                        } finally {
                            backdrop?.recycle()
                        }
                    }
                    val first = pictures.last()
                    val file = File(app.cacheDir, "video/replay.mp4")
                    val captions = ReplayVideo.Captions(
                        original = app.getString(R.string.replay_original),
                        result = app.getString(R.string.replay_result),
                        before = app.getString(R.string.replay_before),
                        after = app.getString(R.string.replay_after),
                        steps = EditReplay.Step.entries.associateWith { app.getString(replayStepLabel(it)) },
                    )
                    ReplayVideo.write(
                        file, EditReplay.videoSize(first.width, first.height), pictures, EditReplay.frames(stages), captions,
                    ) { p -> exportProgress(0.7f + 0.3f * p) }
                    VideoExporter.publish(app, file, target)
                    Message.REPLAY_SAVED
                } catch (e: ExportCancelledException) {
                    VideoExporter.discard(app, target)
                    Message.EXPORT_CANCELLED
                } catch (e: OutOfMemoryError) {
                    VideoExporter.discard(app, target)
                    Message.OUT_OF_MEMORY
                } catch (e: Exception) {
                    Log.e(TAG, "Edit video failed", e)
                    VideoExporter.discard(app, target)
                    Message.REPLAY_FAILED
                } finally {
                    pictures.forEach(Bitmap::recycle)
                }
            }
            _state.update { it.copy(exportProgress = null, exportCancelling = false, message = done) }
        }.invokeOnCompletion { work.close() }
    }

    /**
     * Renders and writes to [destination]. A file this app [created] is finished or removed
     * here; one the user picked is removed on failure only if it is still empty.
     */
    fun export(destination: Uri, options: ExportOptions, created: Boolean = false, done: Message = Message.EXPORTED) {
        val image = _state.value.image ?: return
        val edit = _state.value.edit
        val lut = _state.value.lut
        val profileLut = _state.value.profileLut
        val work = startExport(Work.Kind.EXPORT)
        viewModelScope.launch {
            val ok = withContext(Dispatchers.Default) {
                val app = getApplication<Application>()
                try {
                    RegionSource.open(app, image.uri).use { original ->
                        // Declared in the file when generative AI substantially changed the photo (EU AI Act).
                        val aiSource = AiDisclosure.sourceType(edit, original.width, original.height)
                        // The subject found on the preview, so the export cuts out what the screen showed.
                        val subjects = previewSubjects(edit, image.preview) ?: SubjectSegmenter.forEdit(app, original, image.base, edit)
                        val (source, render) = Exporter.prepare(app, original, image.base, edit, options, image.uri)
                        source.use {
                            ExportWriter.renderAndWrite(
                                app, it, image.base, edit, lut, profileLut, subjects, image.lens, render, options, image.uri, destination, aiSource,
                            ) { p -> exportProgress(p) }
                        }
                    }
                    if (created) ExportDestination.finish(app, destination)
                    done
                } catch (e: ExportCancelledException) {
                    discard(app, destination, created)
                    Message.EXPORT_CANCELLED
                } catch (e: OutOfMemoryError) {
                    discard(app, destination, created)
                    Message.OUT_OF_MEMORY
                } catch (e: Exception) {
                    Log.e(TAG, "Export failed", e)
                    discard(app, destination, created)
                    Message.EXPORT_FAILED
                }
            }
            _state.update { it.copy(exportProgress = null, exportCancelling = false, message = ok) }
        }.invokeOnCompletion { work.close() }
    }

    private fun discard(app: Application, destination: Uri, created: Boolean) =
        if (created) ExportDestination.discard(app, destination) else ExportDestination.discardPicked(app, destination)

    /** Stops the export or edit video under way, within a tile; the file being written is discarded. */
    fun cancelExport() {
        if (_state.value.exportProgress == null) return
        exportCancelled = true
        AiUpscaler.cancel()
        _state.update { it.copy(exportCancelling = true) }
    }

    @Volatile private var exportCancelled = false

    /** The export under way, for its notification. */
    @Volatile private var exportWork: Work.Task? = null

    /** Returns the work to close once the export ends. */
    private fun startExport(kind: Work.Kind): Work.Task {
        exportCancelled = false
        AiUpscaler.resetCancel()
        _state.update { it.copy(exportProgress = 0f, exportCancelling = false) }
        return Work.begin(getApplication(), kind).also { exportWork = it }
    }

    /** Shows [p] (0 to 1) of the export done, or stops it there if it was cancelled. */
    private fun exportProgress(p: Float) {
        if (exportCancelled) throw ExportCancelledException()
        _state.update { s -> s.copy(exportProgress = p) }
        exportWork?.progress(p)
    }

    fun messageShown() = _state.update { it.copy(message = null) }

    // --- Internals ---------------------------------------------------------------------------

    private inline fun updateLive(crossinline transform: (EditState) -> EditState) =
        _state.update { it.copy(edit = transform(it.edit)) }

    private fun applyHistory(edit: EditState) {
        _state.update { it.copy(edit = edit).withHistory() }
        persist(edit)
    }

    private fun EditorUiState.withHistory() = copy(
        canUndo = history.canUndo, canRedo = history.canRedo,
        historyStates = history.states, historyPosition = history.position,
    )

    private fun persist(edit: EditState) {
        val uri = _state.value.image?.uri ?: return
        val version = _state.value.version
        viewModelScope.launch(saveDispatcher) {
            runCatching { recipes.save(uri, edit, version) }.onFailure { Log.w(TAG, "Cannot save recipe", it) }
        }
    }

    private companion object {
        const val TAG = "EditorViewModel"
        const val DENOISE_BLEND_DELAY_MS = 80L

        /** How long the sliders of the filters must rest before the style is worked out again. */
        const val STYLE_DELAY_MS = 250L
        const val SPOT_VIEW_DELAY_MS = 120L

        /** Blemishes are looked for on the retouched preview made at most this large. */
        const val BLEMISH_LONG_EDGE = 1600.0

        /** Least distance between lasso points, source-normalized. */
        const val LASSO_STEP = 0.002f
    }
}
