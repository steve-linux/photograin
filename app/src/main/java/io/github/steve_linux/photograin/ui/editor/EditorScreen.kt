// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.BoxWithConstraints
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import android.content.res.Configuration
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Redo
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Adjust
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.FullscreenExit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.ObjectRemover
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.model.EditedTools
import io.github.steve_linux.photograin.model.HslControl
import io.github.steve_linux.photograin.model.Params
import io.github.steve_linux.photograin.model.ToolGroup
import io.github.steve_linux.photograin.render.RgbHistogram
import io.github.steve_linux.photograin.ui.guide.guideTopicFor
import io.github.steve_linux.photograin.ui.theme.PhotoWorkspaceTheme
import io.github.steve_linux.photograin.ui.theme.PhotoBackgroundDark
import io.github.steve_linux.photograin.ui.theme.PhotoBackgroundLight
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

@Composable
fun EditorScreen(
    viewModel: EditorViewModel,
    onClose: () -> Unit,
    onGuide: (topic: Int) -> Unit,
    /** Opens the settings over the editor, as for importing a model pack. */
    onSettings: () -> Unit = {},
) {
    PhotoWorkspaceTheme { PhotoWorkspace(viewModel, onClose, onGuide, onSettings) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhotoWorkspace(
    viewModel: EditorViewModel,
    onClose: () -> Unit,
    onGuide: (topic: Int) -> Unit,
    onSettings: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val settings by remember { SettingsStore.get(context) }.state.collectAsStateWithLifecycle()
    var showExport by rememberSaveable { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<ExportOptions?>(null) }
    // The dialog reopens with the last choices for this photo session, else the settings' defaults.
    var lastExport by remember { mutableStateOf<ExportOptions?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var showInfo by remember { mutableStateOf(false) }
    var showCopy by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showVersions by rememberSaveable { mutableStateOf(false) }
    var showActions by rememberSaveable { mutableStateOf(false) }
    // In the assistant: 0 its advice, 1 the AI tools.
    var assistantMode by rememberSaveable { mutableStateOf(0) }
    var showReset by rememberSaveable { mutableStateOf(false) }
    var editTool by rememberSaveable { mutableStateOf(ToolGroup.LIGHT) }
    val edited = remember(state.edit) { EditedTools.of(state.edit) }

    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Folded away, only the bars stay and the photo takes the room. Tapping the open tool again
    // folds or unfolds its panel, as in Lightroom; another tool always opens unfolded.
    var panelOpen by rememberSaveable { mutableStateOf(true) }

    fun selectTool(tool: ToolGroup, toggle: Boolean = false) {
        val again = toggle && !showActions && tool == state.tool
        panelOpen = if (again && !landscape) !panelOpen else true
        showActions = false
        viewModel.selectTool(tool)
        // Effects and Graphics share one mode id; each opens on a tab of its own.
        if (tool == ToolGroup.EFFECTS && state.effectsMode !in EFFECTS_MODES) viewModel.setEffectsMode(0)
        if (tool == ToolGroup.DECOR && state.effectsMode !in DECOR_MODES) viewModel.setEffectsMode(1)
        if (tool in colorAndToneTools) editTool = tool
    }
    var lightCurves by rememberSaveable { mutableStateOf(false) }
    var colorMode by rememberSaveable { mutableStateOf(0) }
    // Looks tool: 0 profiles, 1 presets and LUTs.
    var lookMode by rememberSaveable { mutableStateOf(1) }
    var detailMode by rememberSaveable { mutableStateOf(0) }
    var hslControl by rememberSaveable { mutableStateOf(HslControl.SATURATION) }
    var histogramOpen by rememberSaveable { mutableStateOf(false) }
    var showClipping by rememberSaveable { mutableStateOf(false) }
    // Off shows the SDR version of an HDR edit on an HDR screen, as Lightroom's "Preview for SDR display".
    var hdrPreview by rememberSaveable { mutableStateOf(true) }
    // The small histogram over the photo, in every tool; a two-finger tap on the photo shows or hides it.
    var histogramOverlay by rememberSaveable { mutableStateOf(false) }
    // The vectorscope beside the histogram in the Light panel.
    var showVectorscope by rememberSaveable { mutableStateOf(false) }
    // The vectorscope on its own over the photo, moved and sized at will; it stays on from one photo to the next.
    val scopePrefs = remember(context) { Preferences(context) }
    var floatingScope by remember { mutableStateOf(scopePrefs.scopeFloating) }
    val setFloatingScope: (Boolean) -> Unit = { floatingScope = it; scopePrefs.scopeFloating = it }
    // A two-finger tap on the photo hides the histogram and the vectorscope over it, and another brings them back.
    var overlaysHidden by rememberSaveable { mutableStateOf(false) }
    // Where the photo shows in the preview, so the vectorscope stays on it and off the bands around it.
    var photoBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    // A second finger on the screen while a Light slider moves: the clipping shows on the photo meanwhile.
    var clippingPeek by remember { mutableStateOf(false) }
    val peekArea = remember { PeekArea() }
    val peekInPanel: (Offset) -> Boolean = remember(peekArea) { { pos -> peekArea.contains(pos) } }
    val setPeek: (Boolean) -> Unit = remember { { clippingPeek = it } }
    val setClipping: (Boolean) -> Unit = remember { { showClipping = it } }
    val histogram = remember(state.image) { mutableStateOf<RgbHistogram?>(null) }
    val receiveHistogram: (RgbHistogram) -> Unit = remember(histogram) { { histogram.value = it } }

    // Full screen hides the bars and panels. Back or the exit control restores the workspace.
    var fullPhoto by rememberSaveable { mutableStateOf(false) }

    BackHandler(onBack = onClose)
    BackHandler(enabled = showActions) { showActions = false }
    LaunchedEffect(showActions) { viewModel.setAssistantOpen(showActions) }
    BackHandler(enabled = fullPhoto) { fullPhoto = false }

    val createDocument = rememberLauncherForActivityResult(CreateImageDocument()) { uri ->
        val options = pendingExport
        if (uri != null && options != null) viewModel.export(uri, options)
        pendingExport = null
    }

    val createReplay = rememberLauncherForActivityResult(CreateImageDocument()) { uri ->
        if (uri != null) viewModel.makeReplay(uri)
    }
    // Before Android 10 the video of the edit goes where the user picks.
    LaunchedEffect(state.askReplayDestination) {
        val name = state.askReplayDestination ?: return@LaunchedEffect
        viewModel.replayDestinationAsked()
        createReplay.launch("video/mp4" to name)
    }

    // The settings name no place to save, or it could not be used: ask with the system dialog.
    LaunchedEffect(state.askDestination) {
        val request = state.askDestination ?: return@LaunchedEffect
        viewModel.destinationAsked()
        pendingExport = request.options
        createDocument.launch(request.options.format.mimeType to request.fileName)
    }

    // The export dialog set to enlarge with AI, which is what "improve quality" means to most people.
    fun enhance() {
        lastExport = (lastExport ?: settings.export).copy(upscale = 2, maxLongEdge = null, aiUpscale = true)
        showExport = true
    }

    fun quickAction(action: QuickAction) {
        fullPhoto = false
        showActions = false
        if (action == QuickAction.ENHANCE) {
            enhance()
        } else {
            selectTool(ToolGroup.LOCAL)
            viewModel.quickAction(action)
        }
    }

    LaunchedEffect(state.pendingAction, state.image != null) {
        val action = state.pendingAction ?: return@LaunchedEffect
        if (state.image == null) return@LaunchedEffect
        viewModel.pendingActionStarted()
        quickAction(action)
    }

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        viewModel.messageShown()
        if (message == Message.LOAD_FAILED) {
            // The editor closes, so a snackbar would vanish with it.
            Toast.makeText(context, messageText(message), Toast.LENGTH_LONG).show()
            onClose()
        } else {
            // Outside this effect: clearing the message restarts it, which would cancel the snackbar.
            val text = context.getString(messageText(message))
            scope.launch { snackbar.showSnackbar(text) }
        }
    }

    val toolbar: @Composable () -> Unit = {
        WorkspaceToolbar(
            tool = state.tool,
            retouch = state.retouchMode,
            actions = showActions,
            hasActions = true,
            onActions = {
                viewModel.setPicker(Picker.NONE)
                showActions = !showActions
                panelOpen = true
            },
            onLooks = { selectTool(ToolGroup.LOOK, toggle = true) },
            onCrop = { selectTool(ToolGroup.CROP, toggle = true) },
            onEdit = { selectTool(editTool, toggle = state.tool in colorAndToneTools) },
            onLocal = { retouch ->
                selectTool(ToolGroup.LOCAL, toggle = state.retouchMode == retouch)
                viewModel.setRetouchMode(retouch)
            },
            edited = edited,
            retouched = state.edit.retouch.isNotEmpty(),
        )
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            if (!fullPhoto) TopAppBar(
                expandedHeight = 48.dp,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                title = {
                    Column {
                        Text(
                            state.image?.displayName.orEmpty(),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        // With several versions, the bar says which one is open.
                        if (state.versions.size > 1) {
                            val open = state.versions.firstOrNull { it.id == state.version }
                            Text(
                                open?.let { versionLabel(it) }.orEmpty(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back))
                    }
                },
                actions = {
                    // Undo and redo side by side, then before/after, share and more, as in Lightroom.
                    IconButton(onClick = viewModel::undo, enabled = state.canUndo) {
                        Icon(Icons.AutoMirrored.Outlined.Undo, stringResource(R.string.undo))
                    }
                    IconButton(onClick = viewModel::redo, enabled = state.canRedo) {
                        Icon(Icons.AutoMirrored.Outlined.Redo, stringResource(R.string.redo))
                    }
                    IconToggleButton(checked = state.split != null, onCheckedChange = { viewModel.toggleSplit() }) {
                        Icon(Icons.Outlined.Compare, stringResource(R.string.compare))
                    }
                    IconButton(onClick = { showExport = true }, enabled = state.image != null) {
                        Icon(Icons.Outlined.Share, stringResource(R.string.export_title))
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(Icons.Outlined.MoreVert, stringResource(R.string.more))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.photo_info)) },
                                leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                enabled = state.image != null,
                                onClick = { menuOpen = false; showInfo = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.photo_full)) },
                                leadingIcon = { Icon(Icons.Outlined.Fullscreen, null) },
                                enabled = state.image != null,
                                onClick = {
                                    menuOpen = false
                                    viewModel.setPicker(Picker.NONE)
                                    fullPhoto = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.histogram_show)) },
                                leadingIcon = { Icon(Icons.Outlined.BarChart, null) },
                                trailingIcon = { if (histogramOverlay) Icon(Icons.Outlined.Check, null) },
                                enabled = state.image != null,
                                onClick = {
                                    menuOpen = false
                                    histogramOverlay = !(histogramOverlay && !overlaysHidden)
                                    overlaysHidden = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.vectorscope)) },
                                leadingIcon = { Icon(Icons.Outlined.Adjust, null) },
                                trailingIcon = { if (floatingScope) Icon(Icons.Outlined.Check, null) },
                                enabled = state.image != null,
                                onClick = {
                                    menuOpen = false
                                    setFloatingScope(!(floatingScope && !overlaysHidden))
                                    overlaysHidden = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.history_title)) },
                                leadingIcon = { Icon(Icons.Outlined.History, null) },
                                enabled = state.image != null,
                                onClick = { menuOpen = false; showHistory = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.versions_title)) },
                                leadingIcon = { Icon(Icons.Outlined.Layers, null) },
                                enabled = state.image != null,
                                onClick = { menuOpen = false; showVersions = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.replay_menu)) },
                                leadingIcon = { Icon(Icons.Outlined.Movie, null) },
                                enabled = state.image != null && state.exportProgress == null,
                                onClick = { menuOpen = false; viewModel.makeReplay() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.copy_adjustments)) },
                                leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                enabled = state.image != null,
                                onClick = { menuOpen = false; showCopy = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.paste_adjustments)) },
                                leadingIcon = { Icon(Icons.Outlined.ContentPaste, null) },
                                enabled = state.hasCopiedAdjustments,
                                onClick = { menuOpen = false; viewModel.pasteAdjustments() },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.reset_menu)) },
                                leadingIcon = { Icon(Icons.Outlined.RestartAlt, null) },
                                enabled = state.image != null,
                                onClick = { menuOpen = false; showReset = true },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tool_help)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.HelpOutline, null) },
                                onClick = {
                                    menuOpen = false
                                    onGuide(guideTopicFor(state.tool, state.retouchMode))
                                },
                            )
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (!fullPhoto && state.image != null && !landscape) toolbar()
        },
    ) { padding ->
        val photo: @Composable (Modifier) -> Unit = { boxModifier ->
            val twoFingerTap = {
                if (histogramOverlay || floatingScope) overlaysHidden = !overlaysHidden
                else { histogramOverlay = true; overlaysHidden = false }
            }
            Box(boxModifier.twoFingerTap(twoFingerTap), contentAlignment = Alignment.Center) {
                if (state.image == null) {
                    CircularProgressIndicator()
                } else {
                    val bg = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) PhotoBackgroundDark else PhotoBackgroundLight
                    val previewState = if (showActions) state.copy(tool = ToolGroup.LOOK, picker = Picker.NONE) else state
                    val diagnostics = previewState.tool == ToolGroup.LIGHT && histogramOpen && !fullPhoto
                    // In Crop the histogram moves below the photo, off the frame's handles.
                    val histogramShown = histogramOverlay && !overlaysHidden
                    val overlayOnPhoto = histogramShown && !diagnostics && previewState.tool != ToolGroup.CROP
                    // Not twice: the open Light histogram already shows it beside the graph.
                    val scopeOnPhoto = floatingScope && !overlaysHidden && !(diagnostics && showVectorscope)
                    // As in Lightroom, a tap on the photo hides the controls and another brings them
                    // back, in the tools where a tap on the photo means nothing else.
                    val tapShowsPhoto = previewState.picker == Picker.NONE && previewState.split == null && when (previewState.tool) {
                        ToolGroup.CROP, ToolGroup.LOCAL -> false
                        ToolGroup.DECOR -> previewState.effectsMode !in setOf(2, 3)
                        else -> true
                    }
                    PhotoView(
                        previewState, viewModel, bg,
                        hslControl = hslControl,
                        onHistogram = receiveHistogram.takeIf { diagnostics || histogramShown || scopeOnPhoto || clippingPeek },
                        showClipping = clippingPeek || ((diagnostics || histogramShown) && showClipping),
                        onTap = { fullPhoto = !fullPhoto }.takeIf { tapShowsPhoto },
                        hdrPreview = hdrPreview,
                        onPhotoBounds = { photoBounds = it },
                    )
                    // An artistic style takes a few seconds: say so on the photo itself, in every
                    // tool, so it is clear the style is still coming.
                    state.styleProgress?.let { progress ->
                        StyleWorking(progress, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
                    }
                    if (overlayOnPhoto) {
                        histogram.value?.let { h ->
                            HistogramGraph(
                                h,
                                Modifier.align(Alignment.TopStart).padding(OVERLAY_MARGIN).size(OVERLAY_WIDTH, OVERLAY_HEIGHT),
                                showClipping = showClipping,
                                onClippingChange = setClipping,
                            )
                        }
                    }
                    if (scopeOnPhoto) {
                        val density = LocalDensity.current
                        // The histogram's corner, with a gap: the vectorscope slides along it instead of covering it.
                        val avoid = with(density) {
                            androidx.compose.ui.geometry.Rect(
                                0f, 0f,
                                (OVERLAY_MARGIN + OVERLAY_WIDTH + 6.dp).toPx(),
                                (OVERLAY_MARGIN + OVERLAY_HEIGHT + 6.dp).toPx(),
                            )
                        }.takeIf { overlayOnPhoto && histogram.value != null }
                        FloatingVectorscope(histogram.value?.vectorscope, area = photoBounds, avoid = avoid)
                    }
                    // With the bars hidden, this is the way back.
                    if (fullPhoto) {
                        FilledTonalIconButton(
                            onClick = { fullPhoto = false },
                            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
                        ) {
                            Icon(Icons.Outlined.FullscreenExit, stringResource(R.string.photo_exit_full))
                        }
                    }
                }
            }
        }
        // The panel row and its slim title bar stay in place; the panel under them scrolls or folds.
        val panelTop: @Composable ColumnScope.() -> Unit = {
            if (!showActions && state.tool in colorAndToneTools) {
                EditCategoryBar(selected = state.tool, onSelect = { selectTool(it, toggle = true) }, edited = edited)
                PanelBar(
                    toolLabel(state.tool),
                    edited = state.tool in edited,
                    onReset = {
                        viewModel.setPicker(Picker.NONE)
                        viewModel.resetPanel(state.tool)
                    },
                    open = panelOpen.takeIf { !landscape },
                    onOpenChange = { panelOpen = it },
                ) {
                    if (state.tool == ToolGroup.LIGHT) {
                        LightPanelActions(
                            autoLightEnabled = !state.autoAdjusting,
                            onAutoLight = {
                                lightCurves = false
                                panelOpen = true
                                viewModel.autoLight()
                            },
                            histogramOpen = histogramOpen,
                            onHistogramOpen = {
                                histogramOpen = it
                                if (it) panelOpen = true
                            },
                        )
                    }
                }
            }
        }
        val panels: @Composable ColumnScope.() -> Unit = {
            if (showActions) {
                val aiTools = QuickAction.availableEntries().isNotEmpty()
                val modes = buildList {
                    add(R.string.assistant_advice)
                    if (aiTools) add(R.string.quick_title)
                }
                val mode = modes.getOrElse(assistantMode) { modes[0] }
                WorkspaceModeTabs(modes, modes.indexOf(mode)) { assistantMode = it }
                if (mode == R.string.quick_title) {
                    QuickActionsBar(onAction = ::quickAction)
                } else {
                    AssistantPanel(
                        facts = state.facts,
                        edit = state.edit,
                        dismissed = state.dismissedAdvice,
                        denoiseAvailable = state.denoiseAvailable,
                        busy = state.autoAdjusting,
                        onFollow = viewModel::followAdvice,
                        onDismiss = viewModel::dismissAdvice,
                    )
                }
            } else if (state.tool == ToolGroup.LOOK && lookMode == 0) {
                WorkspaceModeTabs(listOf(R.string.profile_title, R.string.tool_look, R.string.art_style_title), lookMode) { lookMode = it }
                ProfilePanel(
                    profile = state.edit.adjustments.profile,
                    // The bundled creative looks are not camera profiles.
                    luts = state.luts.filterNot { it.builtIn },
                    lutLoaded = state.profileLut != null,
                    onSelect = viewModel::selectProfile,
                    onSelectLut = viewModel::selectProfileLut,
                    onImport = viewModel::importProfile,
                    onDeleteLut = viewModel::deleteLut,
                    onAmount = viewModel::setProfileAmount,
                    onAmountFinished = viewModel::commit,
                )
            } else if (state.tool == ToolGroup.LOOK && lookMode == 2) {
                WorkspaceModeTabs(listOf(R.string.profile_title, R.string.tool_look, R.string.art_style_title), lookMode) { lookMode = it }
                ArtStylePanel(
                    adjustments = state.edit.adjustments,
                    stylesPack = state.stylesPack,
                    facesPack = state.facesPack,
                    progress = state.styleProgress,
                    onSelect = viewModel::setArtStyle,
                    onImage = viewModel::setArtStyleImage,
                    onAmount = viewModel::setArtStyleAmount,
                    onOptions = { first, second -> viewModel.setArtStyleOptions(first, second) },
                    onChangeFinished = viewModel::commit,
                    onOpenModels = onSettings,
                )
            } else if (state.tool == ToolGroup.LOOK) {
                WorkspaceModeTabs(listOf(R.string.profile_title, R.string.tool_look, R.string.art_style_title), lookMode) { lookMode = it }
                LookPanel(
                    edit = state.edit,
                    lutLoaded = state.lut != null,
                    luts = state.luts,
                    userPresets = state.userPresets,
                    suggestions = state.suggestions,
                    analyzing = state.analyzing,
                    masksPack = state.masksPack,
                    findingAreas = state.findingSubject || state.findingSky || state.findingRegions || state.findingDepth,
                    onApplyPreset = viewModel::applyPreset,
                    onSavePreset = viewModel::savePreset,
                    onDeletePreset = viewModel::deletePreset,
                    onRenamePreset = viewModel::renamePreset,
                    onDuplicatePreset = viewModel::duplicatePreset,
                    onImportLut = viewModel::importLut,
                    onSelectLut = viewModel::selectLut,
                    onDeleteLut = viewModel::deleteLut,
                    onAmount = viewModel::setLookAmount,
                    onAmountFinished = viewModel::commit,
                    onImportLightroom = viewModel::importLightroomPresets,
                )
            } else if (state.tool == ToolGroup.EFFECTS) {
                EffectsModeSelector(state.effectsMode, viewModel::setEffectsMode)
                AdjustmentPanel(
                    group = ToolGroup.EFFECTS,
                    parameterIds = when (state.effectsMode) {
                        4 -> Params.all.filter { it.id.startsWith("vignette") }.map { it.id }.toSet()
                        5 -> setOf("grain", "grainSize", "grainRoughness")
                        6 -> setOf("glow", "glowSize", "glowThreshold")
                        7 -> setOf("halation", "halationSize")
                        8 -> setOf("motionBlur", "motionAngle", "zoomBlur", "zoomX", "zoomY")
                        9 -> setOf("lightRays", "lightRaysLength", "lightRaysX", "lightRaysY")
                        10 -> setOf("fog", "fogDistance", "fogWarmth")
                        11 -> setOf("relight", "relightX", "relightY", "relightSize", "relightWarmth")
                        else -> setOf("texture", "clarity", "dehaze")
                    },
                    adjustments = state.edit.adjustments,
                    onChange = viewModel::setParam,
                    onChangeFinished = viewModel::commit,
                    onReset = viewModel::resetParam,
                )
            } else if (state.tool == ToolGroup.DECOR) {
                DecorModeSelector(state.effectsMode, viewModel::setEffectsMode)
                when (state.effectsMode) {
                    3 -> ShapesPanel(
                        shapes = state.edit.shapes,
                        selected = state.activeShape,
                        onAdd = viewModel::addShape,
                        onSelect = viewModel::selectShape,
                        onChange = viewModel::setShape,
                        onDelete = viewModel::deleteShape,
                        onChangeFinished = viewModel::commit,
                    )
                    2 -> TextPanel(
                        texts = state.edit.texts,
                        selected = state.activeText,
                        onAdd = viewModel::addText,
                        onSelect = viewModel::selectText,
                        onChange = viewModel::setText,
                        onDelete = viewModel::deleteText,
                        onChangeFinished = viewModel::commit,
                    )
                    else -> FramePanel(state.edit.frame, viewModel::setFrame, viewModel::commit)
                }
            } else if (state.tool == ToolGroup.LOCAL) {
                if (state.retouchMode) {
                    RetouchPanel(
                        spots = state.edit.retouch,
                        selected = state.activeSpot,
                        type = state.spotType,
                        size = state.spotSize,
                        canRemove = ObjectRemover.available,
                        removing = state.removing,
                        finding = state.findingDistractions,
                        showSpots = state.showSpots,
                        sensitivity = state.spotSensitivity,
                        onRemovePeople = viewModel::removePeople,
                        onRemoveDust = viewModel::removeDust,
                        onRemoveBlemishes = viewModel::removeBlemishes,
                        onShowSpots = viewModel::setShowSpots,
                        onSensitivity = viewModel::setSpotSensitivity,
                        onType = viewModel::setSpotType,
                        onSize = viewModel::setSpotSize,
                        onSpot = viewModel::setSpot,
                        onDelete = viewModel::deleteSpot,
                        onChangeFinished = viewModel::commit,
                    )
                } else {
                    LocalPanel(
                        masks = state.edit.masks,
                        selectedPart = state.activeMaskPart,
                        onSelectPart = viewModel::selectMaskPart,
                        onAddPart = viewModel::addMaskPart,
                        onDeletePart = viewModel::deleteMaskPart,
                        onMovePart = viewModel::moveMaskPart,
                        onRename = viewModel::renameMask,
                        onSaveAsPreset = viewModel::saveMaskPreset,
                        onEnabled = viewModel::enableMask,
                        selected = state.activeMask,
                        showMask = state.showMask,
                        onAdd = viewModel::addMask,
                        onSelect = viewModel::selectMask,
                        onDelete = viewModel::deleteMask,
                        onDuplicate = viewModel::duplicateMask,
                        onParam = viewModel::setMaskParam,
                        onResetParam = viewModel::resetMaskParam,
                        onCurves = viewModel::setMaskCurves,
                        onColorGrade = viewModel::setMaskColorGrade,
                        onShape = viewModel::setMaskShape,
                        onInvert = viewModel::setMaskInvert,
                        onShowMask = viewModel::setShowMask,
                        onChangeFinished = viewModel::commit,
                        brush = state.brush,
                        onBrush = viewModel::setBrush,
                        picking = state.picker == Picker.MASK_COLOR,
                        onPicking = { viewModel.setPicker(if (it) Picker.MASK_COLOR else Picker.NONE) },
                        findingSubject = state.findingSubject,
                        findingSky = state.findingSky,
                        findingRegions = state.findingRegions,
                        selectingObject = state.selectingObject,
                        onClearObject = viewModel::clearObject,
                        onRemoveBackground = viewModel::removeBackground,
                        onBlurBackground = viewModel::blurBackground,
                        onBlurByDepth = viewModel::blurByDepth,
                        findingDepth = state.findingDepth,
                        depthPack = state.depthPack,
                        onBackground = viewModel::setMaskBackground,
                        onBackgroundImage = viewModel::setMaskBackgroundImage,
                        importingBackdrop = state.importingBackdrop,
                        placing = state.placing,
                        onPlacing = viewModel::setPlacing,
                        onResetPlacement = viewModel::resetPlacement,
                    )
                }
            } else if (state.tool == ToolGroup.CROP) {
                if (histogramOverlay && !overlaysHidden) {
                    HistogramGraph(
                        histogram.value,
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(OVERLAY_HEIGHT),
                        showClipping = showClipping,
                        onClippingChange = setClipping,
                    )
                }
                CropPanel(
                    geometry = state.edit.geometry,
                    onAspect = viewModel::setAspect,
                    onStraighten = viewModel::setStraighten,
                    onStraightenFinished = viewModel::commit,
                    onPerspective = viewModel::setPerspective,
                    onRotate = viewModel::rotate,
                    onFlipH = viewModel::flipHorizontal,
                    onFlipV = viewModel::flipVertical,
                    onReset = viewModel::resetGeometry,
                    quadDraft = state.quadDraft,
                    onAutoStraighten = viewModel::autoStraighten,
                    onUpright = viewModel::autoUpright,
                    onStartQuad = viewModel::startQuad,
                    onApplyQuad = viewModel::applyQuad,
                    onCancelQuad = viewModel::cancelQuad,
                    onRemoveQuad = viewModel::removeQuad,
                    guidesDraft = state.guidesDraft,
                    onStartGuides = viewModel::startGuides,
                    onApplyGuides = viewModel::applyGuides,
                    onCancelGuides = viewModel::cancelGuides,
                    onRemoveLastGuide = viewModel::removeLastGuide,
                    onRemoveGuides = viewModel::removeGuides,
                    onTransform = viewModel::setTransform,
                )
            } else if (state.tool == ToolGroup.OPTICS) {
                OpticsPanel(
                    profile = state.image?.lens,
                    edit = state.edit,
                    onLensCorrection = viewModel::setLensCorrection,
                    onRemoveChromaticAberration = viewModel::setRemoveChromaticAberration,
                    onDistortion = viewModel::setLensDistortion,
                    onVignetting = viewModel::setLensVignetting,
                    onDefringe = viewModel::setDefringe,
                    picking = state.picker == Picker.DEFRINGE,
                    onPicking = { viewModel.setPicker(if (it) Picker.DEFRINGE else Picker.NONE) },
                    onChangeFinished = viewModel::commit,
                )
            } else {
                if (state.tool == ToolGroup.LIGHT) {
                    HistogramPanel(
                        histogram = histogram.value,
                        autoLightEnabled = !state.autoAdjusting,
                        onAutoLight = {
                            lightCurves = false
                            viewModel.autoLight()
                        },
                        expanded = histogramOpen,
                        onExpandedChange = { histogramOpen = it },
                        showClipping = showClipping,
                        onClippingChange = { showClipping = it },
                        showVectorscope = showVectorscope,
                        onVectorscopeChange = { showVectorscope = it },
                        chips = false,
                    )
                    PanelModeSelector(
                        secondLabel = R.string.mode_curves,
                        showSecond = lightCurves,
                        onSelect = { lightCurves = it },
                    )
                } else if (state.tool == ToolGroup.COLOR) {
                    val modes = listOf(
                        R.string.panel_balance, R.string.panel_mix, R.string.panel_point_color,
                        R.string.mode_grading, R.string.mode_monochrome, R.string.mode_calibration,
                    )
                    WorkspaceModeTabs(modes, colorMode, scrollable = true) { index ->
                        if (colorMode != index) {
                            viewModel.setPicker(Picker.NONE)
                            viewModel.setShowPointRange(false)
                        }
                        colorMode = index
                    }
                }
                if (state.tool == ToolGroup.DETAIL) {
                    WorkspaceModeTabs(listOf(R.string.panel_sharpening, R.string.panel_noise, R.string.panel_color_noise), detailMode) { detailMode = it }
                }
                when {
                    state.tool == ToolGroup.LIGHT && lightCurves -> CurvesPanel(
                        curves = state.edit.adjustments.curves,
                        onChange = viewModel::setCurves,
                        onChangeFinished = viewModel::commit,
                    )
                    state.tool == ToolGroup.COLOR && colorMode == 1 -> HslPanel(
                        hsl = state.edit.adjustments.hsl,
                        band = state.hslBand,
                        onBand = viewModel::selectHslBand,
                        targeting = state.picker == Picker.HSL,
                        onTargeting = { viewModel.setPicker(if (it) Picker.HSL else Picker.NONE) },
                        control = hslControl,
                        onControl = { hslControl = it },
                        onChange = viewModel::setHsl,
                        onChangeFinished = viewModel::commit,
                    )
                    state.tool == ToolGroup.COLOR && colorMode == 2 -> PointColorPanel(
                        points = state.edit.adjustments.pointColors,
                        selected = state.activePointColor,
                        picking = state.picker == Picker.POINT_COLOR,
                        onPicking = { viewModel.setPicker(if (it) Picker.POINT_COLOR else Picker.NONE) },
                        onSelect = viewModel::selectPointColor,
                        onChange = viewModel::setPointColor,
                        onChangeFinished = viewModel::commit,
                        onDelete = viewModel::deletePointColor,
                        showRange = state.showPointRange,
                        onShowRange = viewModel::setShowPointRange,
                    )
                    state.tool == ToolGroup.COLOR && colorMode == 3 -> ColorGradePanel(
                        grade = state.edit.adjustments.colorGrade,
                        onChange = viewModel::setColorGrade,
                        onCommit = viewModel::commit,
                    )
                    state.tool == ToolGroup.COLOR && colorMode == 4 -> MonochromePanel(
                        mix = state.edit.adjustments.monochrome,
                        onChange = viewModel::setMonochrome,
                        onCommit = viewModel::commit,
                    )
                    state.tool == ToolGroup.COLOR && colorMode == 5 -> CalibrationPanel(
                        calibration = state.edit.adjustments.calibration,
                        onChange = viewModel::setCalibration,
                        onCommit = viewModel::commit,
                    )
                    else -> {
                        if (state.tool == ToolGroup.DETAIL && detailMode == 1) {
                            AiDenoiseStatus(available = state.denoiseAvailable, progress = state.denoiseProgress)
                        }
                        val rawColor = state.image?.rawColor
                        if (state.tool == ToolGroup.COLOR && rawColor != null) {
                            RawWhiteBalancePanel(
                                color = rawColor,
                                wb = state.edit.adjustments.rawWhiteBalance,
                                picking = state.picker == Picker.WHITE_BALANCE,
                                autoEnabled = !state.autoAdjusting,
                                onPreset = viewModel::setRawWhiteBalance,
                                onPicking = { viewModel.setPicker(if (it) Picker.WHITE_BALANCE else Picker.NONE) },
                                onKelvin = { viewModel.setRawTemperature(kelvin = it) },
                                onTint = { viewModel.setRawTemperature(tint = it) },
                                onChangeFinished = viewModel::commit,
                            )
                        } else if (state.tool == ToolGroup.COLOR) {
                            WhiteBalancePicker(
                                picking = state.picker == Picker.WHITE_BALANCE,
                                onPicking = { viewModel.setPicker(if (it) Picker.WHITE_BALANCE else Picker.NONE) },
                                autoEnabled = !state.autoAdjusting,
                                onAuto = viewModel::autoWhiteBalance,
                            )
                        }
                        AdjustmentPanel(
                            group = state.tool,
                            parameterIds = if (state.tool == ToolGroup.COLOR && rawColor != null) {
                                // RAW files show temperature in kelvin above; the relative sliders
                                // stay only for older edits that use them.
                                val a = state.edit.adjustments
                                setOfNotNull(
                                    "temperature".takeIf { a.temperature != 0f },
                                    "tint".takeIf { a.tint != 0f },
                                    "vibrance", "saturation",
                                )
                            } else if (state.tool == ToolGroup.DETAIL) {
                                if (detailMode == 0) setOf("sharpness", "sharpnessRadius", "sharpnessMasking")
                                else if (detailMode == 1) setOfNotNull("aiDenoise".takeIf { state.denoiseAvailable }, "noiseReduction")
                                else setOf("colorNoiseReduction", "moire")
                            } else null,
                            adjustments = state.edit.adjustments,
                            onChange = viewModel::setParam,
                            onChangeFinished = viewModel::commit,
                            onReset = viewModel::resetParam,
                            header = if (state.tool == ToolGroup.LIGHT) {
                                {
                                    HdrControls(
                                        on = state.edit.adjustments.hdr,
                                        onChange = viewModel::setHdr,
                                        preview = hdrPreview,
                                        onPreview = { hdrPreview = it },
                                    )
                                }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
        }
        val peek: Modifier.() -> Modifier = {
            onGloballyPositioned { peekArea.origin = it.positionInWindow() }
                .secondFingerPeek(
                    enabled = state.tool == ToolGroup.LIGHT && !lightCurves && !showActions && !fullPhoto && (landscape || panelOpen) && state.image != null,
                    inPanel = peekInPanel,
                    onPeek = setPeek,
                )
        }
        if (landscape && state.image != null && !fullPhoto) {
            // Turned sideways, as in Lightroom: the photo on the left, the tools in a column on the right.
            Row(Modifier.fillMaxSize().padding(padding).peek()) {
                photo(Modifier.weight(1f).fillMaxHeight())
                VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(Modifier.width(SIDE_PANEL_WIDTH).fillMaxHeight().onGloballyPositioned { peekArea.panel = it.boundsInWindow() }) {
                    panelTop()
                    PanelArea(Modifier.weight(1f).fillMaxWidth()) {
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { panels() }
                    }
                    toolbar()
                }
            }
        } else {
            BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                // The photo always keeps at least half of the screen: the tools under it get only
                // what is left, and their panel scrolls inside that or folds away completely.
                // Crop leaves a wider margin around the picture for its handles: see PhotoView.
                val photoMargin = if (state.tool == ToolGroup.CROP) 28.dp else 8.dp
                val toolsMax = (maxHeight - photoMinHeight(photoMargin)).coerceAtLeast(0.dp)
                Column(Modifier.fillMaxSize().peek()) {
                    photo(Modifier.weight(1f).fillMaxWidth())
                    if (state.image != null && !fullPhoto) {
                        Column(Modifier.fillMaxWidth().heightIn(max = toolsMax)) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            panelTop()
                            if (panelOpen) {
                                // One scrolling area that fills all the space left under the photo.
                                PanelArea(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                                    Column(
                                        Modifier.fillMaxWidth()
                                            .onGloballyPositioned { peekArea.panel = it.boundsInWindow() }
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        panels()
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showReset && state.image != null) {
        ResetDialog(
            canResetToOpen = state.historyStates.firstOrNull()?.let { it != state.edit } == true,
            onDismiss = { showReset = false },
            onChoose = { choice ->
                showReset = false
                viewModel.setPicker(Picker.NONE)
                when (choice) {
                    ResetChoice.ADJUSTMENTS -> viewModel.resetAdjustments()
                    ResetChoice.ALL -> viewModel.resetAll()
                    ResetChoice.TO_OPEN -> viewModel.resetToOpen()
                }
            },
        )
    }

    if (showCopy && state.image != null) {
        CopyAdjustmentsDialog(
            adjustments = state.edit.adjustments,
            onDismiss = { showCopy = false },
            onCopy = { groups ->
                viewModel.copyAdjustments(groups)
                showCopy = false
            },
        )
    }
    if (showInfo) {
        state.image?.let { PhotoInfoDialog(it, onDismiss = { showInfo = false }) }
    }
    if (showHistory) {
        EditHistoryDialog(
            states = state.historyStates, current = state.historyPosition,
            onRestore = { viewModel.restoreHistory(it); showHistory = false },
            onDismiss = { showHistory = false },
        )
    }
    if (showVersions) {
        state.image?.let { image ->
            VersionsDialog(
                uri = image.uri,
                versions = state.versions,
                current = state.version,
                edit = state.edit,
                onOpen = { showVersions = false; viewModel.switchVersion(it) },
                onNew = { showVersions = false; viewModel.newVersion(it) },
                onRename = viewModel::renameVersion,
                onDelete = viewModel::deleteVersion,
                onDismiss = { showVersions = false },
            )
        }
    }
    if (showExport) {
        ExportDialog(
            initial = lastExport ?: settings.export,
            sizeFor = viewModel::exportSize,
            hdr = state.edit.adjustments.hdr,
            onDismiss = { showExport = false },
            onExport = { options ->
                showExport = false
                lastExport = options
                viewModel.export(options)
            },
        )
    }
    state.exportProgress?.let { ExportProgressDialog(it, state.exportCancelling, onCancel = viewModel::cancelExport) }
}

@Composable
private fun PanelModeSelector(
    secondLabel: Int,
    showSecond: Boolean,
    onSelect: (Boolean) -> Unit,
    firstLabel: Int = R.string.mode_basic,
) {
    WorkspaceModeTabs(listOf(firstLabel, secondLabel), if (showSecond) 1 else 0) {
        onSelect(it == 1)
    }
}

internal fun messageText(m: Message): Int = when (m) {
    Message.EXPORTED -> R.string.msg_exported
    Message.EXPORTED_TO_PICTURES -> R.string.msg_exported_pictures
    Message.EXPORTED_TO_DOWNLOADS -> R.string.msg_exported_downloads
    Message.EXPORT_FAILED -> R.string.msg_export_failed
    Message.EXPORT_CANCELLED -> R.string.msg_export_cancelled
    Message.REPLAY_SAVED -> R.string.msg_replay_saved
    Message.REPLAY_NOTHING -> R.string.msg_replay_nothing
    Message.REPLAY_FAILED -> R.string.msg_replay_failed
    Message.LOAD_FAILED -> R.string.msg_load_failed
    Message.ADJUSTMENTS_COPIED -> R.string.msg_copied
    Message.ADJUSTMENTS_PASTED -> R.string.msg_pasted
    Message.RECIPE_UNREADABLE -> R.string.msg_recipe_unreadable
    Message.OUT_OF_MEMORY -> R.string.msg_out_of_memory
    Message.LUT_IMPORTED -> R.string.msg_lut_imported
    Message.LUT_PACK_IMPORTED -> R.string.msg_lut_pack_imported
    Message.LUT_INVALID -> R.string.msg_lut_invalid
    Message.PROFILE_IMPORTED -> R.string.msg_profile_imported
    Message.PROFILE_INVALID -> R.string.msg_profile_invalid
    Message.LUT_MISSING -> R.string.look_lut_missing
    Message.PRESET_SAVED -> R.string.msg_preset_saved
    Message.PRESET_FAILED -> R.string.msg_preset_failed
    Message.XMP_IMPORTED -> R.string.msg_xmp_imported
    Message.XMP_IMPORTED_PARTIAL -> R.string.msg_xmp_imported_partial
    Message.XMP_INVALID -> R.string.msg_xmp_invalid
    Message.MASKS_FULL -> R.string.msg_masks_full
    Message.PRESET_MASK_ADDED -> R.string.msg_preset_mask_added
    Message.AUTO_WB_UNAVAILABLE -> R.string.msg_auto_wb_unavailable
    Message.AUTO_LIGHT_UNAVAILABLE -> R.string.msg_auto_light_unavailable
    Message.HSL_COLOR_NOT_FOUND -> R.string.msg_hsl_color_not_found
    Message.HORIZON_NOT_FOUND -> R.string.msg_horizon_not_found
    Message.GUIDES_UNUSABLE -> R.string.msg_guides_unusable
    Message.SUBJECT_FAILED -> R.string.msg_subject_failed
    Message.SKY_NOT_FOUND -> R.string.msg_sky_not_found
    Message.SKY_FAILED -> R.string.msg_sky_failed
    Message.REGION_NOT_FOUND -> R.string.msg_region_not_found
    Message.REGION_FAILED -> R.string.msg_region_failed
    Message.MASKS_PACK_MISSING -> R.string.msg_masks_pack_missing
    Message.DEPTH_PACK_MISSING -> R.string.msg_depth_pack_missing
    Message.DEPTH_FAILED -> R.string.msg_depth_failed
    Message.REMOVE_FAILED -> R.string.msg_remove_failed
    Message.UPRIGHT_NOT_FOUND -> R.string.msg_upright_not_found
    Message.UPRIGHT_TOO_STRONG -> R.string.msg_upright_too_strong
    Message.UPRIGHT_ALREADY_STRAIGHT -> R.string.msg_upright_already_straight
    Message.PEOPLE_NOT_FOUND -> R.string.msg_people_not_found
    Message.DUST_NOT_FOUND -> R.string.msg_dust_not_found
    Message.SKIN_NOT_FOUND -> R.string.msg_skin_not_found
    Message.BLEMISHES_NOT_FOUND -> R.string.msg_blemishes_not_found
    Message.FRINGE_NOT_FOUND -> R.string.msg_fringe_not_found
    Message.DISTRACTIONS_FAILED -> R.string.msg_distractions_failed
    Message.DENOISE_FAILED -> R.string.msg_denoise_failed
    Message.DENOISE_MEMORY -> R.string.msg_denoise_memory
    Message.STYLE_FAILED -> R.string.msg_style_failed
    Message.STYLE_MEMORY -> R.string.msg_style_memory
    Message.BACKDROP_FAILED -> R.string.msg_backdrop_failed
}

/** ACTION_CREATE_DOCUMENT with the MIME type chosen at launch time: input is (mimeType, fileName). */
private class CreateImageDocument : ActivityResultContract<Pair<String, String>, Uri?>() {
    override fun createIntent(context: Context, input: Pair<String, String>) =
        Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType(input.first)
            .putExtra(Intent.EXTRA_TITLE, input.second)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? = intent?.data
}

/** The least share of the screen's height the photo or video keeps while editing, upright. */
private const val PHOTO_MIN_SCREEN_SHARE = 0.52f

/**
 * Height the photo (or video) area keeps at least, upright: half of the whole screen, status and
 * navigation bars included, whatever the panel, plus the [margin] the view leaves around the
 * picture on each side, so the picture itself, not just its area, gets half the screen.
 */
@Composable
internal fun photoMinHeight(margin: Dp = 8.dp): Dp {
    // The window's full height: Configuration.screenHeightDp leaves the system bars out, and
    // half of that came to only about 45% of the real screen.
    val screen = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return screen * PHOTO_MIN_SCREEN_SHARE + margin * 2
}

/** Width of the tool column beside the photo when the phone is held sideways. */
private val SIDE_PANEL_WIDTH = 340.dp

/** Size of the histogram over the photo. */
private val OVERLAY_WIDTH = 132.dp
private val OVERLAY_MARGIN = 12.dp
private val OVERLAY_HEIGHT = 68.dp

/** Where the tool panels sit, in window coordinates, and where the touch container starts. */
private class PeekArea {
    var origin: Offset = Offset.Zero
    var panel: Rect = Rect.Zero
    fun contains(local: Offset): Boolean = panel.contains(local + origin)
}

/** The pill on the photo while an artistic style is worked out: a spinner, and how far it is when that is known. */
@Composable
private fun StyleWorking(progress: Float, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        tonalElevation = 3.dp,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            Text(
                if (progress > 0f && progress < 1f) {
                    stringResource(R.string.art_style_working, (progress * 100).roundToInt())
                } else {
                    stringResource(R.string.art_style_working_short)
                },
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 10.dp),
            )
        }
    }
}
