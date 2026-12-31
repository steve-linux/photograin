// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.video

import androidx.compose.ui.platform.LocalView
import io.github.steve_linux.photograin.ui.editor.CompactSlider
import io.github.steve_linux.photograin.ui.editor.photoMinHeight
import io.github.steve_linux.photograin.ui.editor.PanelArea
import io.github.steve_linux.photograin.ui.editor.CompactRangeSlider
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.SurfaceTexture
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.Params
import io.github.steve_linux.photograin.model.VideoAdjustments
import io.github.steve_linux.photograin.model.VideoEdit
import io.github.steve_linux.photograin.model.VideoTrim
import io.github.steve_linux.photograin.data.VideoExporter
import io.github.steve_linux.photograin.render.LiveLook
import io.github.steve_linux.photograin.render.LiveRenderer
import io.github.steve_linux.photograin.render.LiveSource
import io.github.steve_linux.photograin.ui.editor.AdjustmentPanel
import io.github.steve_linux.photograin.ui.editor.LookPanel
import io.github.steve_linux.photograin.ui.editor.PanelHeader
import io.github.steve_linux.photograin.ui.live.LiveView
import io.github.steve_linux.photograin.ui.theme.PhotoWorkspaceTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint

/**
 * The video editor: the preview plays through the same GPU pipeline as photos, so presets,
 * LUTs and sliders show live; the timeline trims the start and end; export writes an MP4.
 */
@Composable
fun VideoScreen(viewModel: VideoViewModel, onClose: () -> Unit) {
    PhotoWorkspaceTheme {
        // The editor's Scaffold sets the text and icon color; here the plain background does not,
        // so without this the top bar and the time stayed black on the dark workspace.
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            VideoWorkspace(viewModel, onClose)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VideoWorkspace(viewModel: VideoViewModel, onClose: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var confirmReset by remember { mutableStateOf(false) }
    var holding by remember { mutableStateOf(false) }

    BackHandler(onBack = onClose)
    // An export takes a while on a phone: the screen should not go dark meanwhile.
    val view = LocalView.current
    val exporting = state.exportProgress != null
    DisposableEffect(exporting) {
        view.keepScreenOn = exporting
        onDispose { view.keepScreenOn = false }
    }

    // --- Player and live view ---------------------------------------------------------------
    val player = remember { ExoPlayer.Builder(context).build() }
    var surfaceTexture by remember { mutableStateOf<SurfaceTexture?>(null) }
    val renderer = remember { LiveRenderer { surfaceTexture = it } }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableLongStateOf(0L) }

    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    renderer.source = LiveSource(videoSize.width, videoSize.height, sizeIsUpright = true)
                    renderer.view?.requestRender()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing = playWhenReady && player.playbackState != Player.STATE_ENDED
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                playing = player.playWhenReady && playbackState != Player.STATE_ENDED
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    DisposableEffect(surfaceTexture) {
        val texture = surfaceTexture
        val surface = texture?.let { Surface(it) }
        if (surface != null) player.setVideoSurface(surface)
        onDispose {
            if (surface != null) {
                player.clearVideoSurface(surface)
                surface.release()
            }
        }
    }
    LaunchedEffect(state.uri) {
        val uri = state.uri ?: return@LaunchedEffect
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.seekTo(state.edit.startMs)
    }
    LifecycleResumeEffect(player) {
        onPauseOrDispose { player.pause() }
    }

    val range = state.edit.range(state.durationMs)
    val currentRange by rememberUpdatedState(range)
    // Follow the playhead; playback stops at the end of the kept part, ready to start again.
    LaunchedEffect(player) {
        while (true) {
            val now = player.currentPosition
            val r = currentRange
            if (player.playWhenReady && r.last > r.first && now >= r.last) {
                player.pause()
                player.seekTo(r.first)
            }
            position = player.currentPosition
            delay(POSITION_INTERVAL_MS)
        }
    }

    val createDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("video/mp4")) { uri ->
        if (uri != null) viewModel.export(uri)
    }
    val canExport = !state.loading && state.exportProgress == null && state.durationMs > 0

    fun startExport() {
        player.pause()
        if (!viewModel.export()) createDocument.launch(VideoExporter.fileName())
    }

    /** Plays the kept part from its start; playback loops within it. */
    fun playKept() {
        player.seekTo(range.first)
        player.play()
    }

    fun togglePlay() {
        // playWhenReady, not isPlaying: while buffering isPlaying is false and a tap must still pause.
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
            player.pause()
        } else {
            if (position < range.first || position >= range.last - 50) player.seekTo(range.first)
            player.play()
        }
    }
    val togglePlayRef = rememberUpdatedState<() -> Unit>(::togglePlay)

    // --- Export ------------------------------------------------------------------------------

    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        viewModel.consumeMessage()
        val text = context.getString(
            when (message) {
                VideoMessage.OPEN_FAILED -> R.string.video_open_failed
                VideoMessage.EXPORTED -> R.string.video_exported
                VideoMessage.EXPORT_FAILED -> R.string.video_export_failed
                VideoMessage.LUT_INVALID -> R.string.msg_lut_invalid
                VideoMessage.PRESET_SAVED -> R.string.msg_preset_saved
                VideoMessage.PRESET_FAILED -> R.string.msg_preset_failed
            },
        )
        val exported = state.exported
        scope.launch {
            if (message == VideoMessage.EXPORTED && exported != null) {
                val result = snackbar.showSnackbar(
                    text, actionLabel = context.getString(R.string.video_play_exported), duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(exported, "video/mp4")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.video_no_player, Toast.LENGTH_SHORT).show()
                    }
                }
            } else {
                snackbar.showSnackbar(text)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // Top bar.
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.close))
                }
                Text(
                    stringResource(R.string.video_title),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { confirmReset = true }, enabled = state.edit != VideoEdit()) {
                    Icon(Icons.Outlined.RestartAlt, contentDescription = stringResource(R.string.reset_all))
                }
                // A labelled button, as the photo editor's export: an icon alone was easy to miss.
                Button(
                    onClick = ::startExport,
                    enabled = canExport,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.padding(end = 4.dp),
                ) {
                    Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.video_export_short), modifier = Modifier.padding(start = 6.dp))
                }
            }

            // As in the photo editor, the video always keeps at least half of the screen: the
            // controls under it get only what is left.
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val controlsMax = (maxHeight - photoMinHeight(margin = 0.dp)).coerceAtLeast(0.dp)
                Column(Modifier.fillMaxSize()) {
                    // Preview: a tap plays or pauses, holding shows the original.
                    Box(
                        Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) {
                            detectTapGestures(
                                onTap = { togglePlayRef.value() },
                                onLongPress = { holding = true },
                                onPress = {
                                    tryAwaitRelease()
                                    holding = false
                                },
                            )
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        LiveView(
                            renderer = renderer,
                            look = LiveLook(VideoAdjustments.sanitize(state.edit.adjustments), state.lut),
                            showOriginal = holding,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (state.loading) CircularProgressIndicator()
                        if (!playing && !state.loading && !holding && state.durationMs > 0) {
                            Icon(
                                Icons.Outlined.PlayArrow,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(64.dp).background(Color.Black.copy(alpha = 0.4f), CircleShape).padding(8.dp),
                            )
                        }
                        if (holding) {
                            Text(
                                stringResource(R.string.video_original),
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.align(Alignment.TopCenter).padding(8.dp)
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)).padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }

                    Column(Modifier.fillMaxWidth().heightIn(max = controlsMax)) {
                        // Transport: play/pause and the playhead within the whole video.
                        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            FilledTonalIconButton(onClick = ::togglePlay, enabled = state.durationMs > 0) {
                                Icon(
                                    if (playing) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                                    contentDescription = stringResource(if (playing) R.string.video_pause else R.string.video_play),
                                )
                            }
                            CompactSlider(
                                value = position.toFloat().coerceIn(0f, state.durationMs.toFloat().coerceAtLeast(1f)),
                                onValueChange = { player.seekTo(it.toLong()); position = it.toLong() },
                                valueRange = 0f..state.durationMs.toFloat().coerceAtLeast(1f),
                                enabled = state.durationMs > 0,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                VideoTrim.format(position) + " / " + VideoTrim.format(state.durationMs),
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                modifier = Modifier.padding(horizontal = 8.dp),
                            )
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // The open tool's panel gets what is left and scrolls inside it.
                        PanelArea(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                            ToolPanel(viewModel, state, player::seekTo, onPlayKept = ::playKept, onExport = ::startExport, canExport = canExport)
                        }

                        // Tools.
                        Row(
                            Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            for (tool in VideoTool.entries) {
                                val edited = when (tool) {
                                    VideoTool.LOOK -> state.edit.adjustments.look.isActive
                                    VideoTool.TRIM -> state.edit.startMs > 0 || state.edit.endMs != null || state.edit.removeAudio
                                    else -> tool.group()?.let { groupEdited(it, state.edit.adjustments) } ?: false
                                }
                                FilterChip(
                                    selected = state.tool == tool,
                                    onClick = { viewModel.selectTool(tool) },
                                    label = { Text(stringResource(tool.label()) + if (edited) " •" else "") },
                                )
                            }
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 96.dp))
    }

    state.exportProgress?.let { progress ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.video_exporting)) },
            text = {
                Column {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    Text(
                        stringResource(R.string.video_exporting_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = viewModel::cancelExport) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.video_reset_title)) },
            text = { Text(stringResource(R.string.video_reset_body)) },
            confirmButton = {
                TextButton(onClick = { confirmReset = false; viewModel.resetAll() }) { Text(stringResource(R.string.reset_all)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Composable
private fun ToolPanel(
    viewModel: VideoViewModel,
    state: VideoUiState,
    seekTo: (Long) -> Unit,
    onPlayKept: () -> Unit,
    onExport: () -> Unit,
    canExport: Boolean,
) {
    val adjustments = state.edit.adjustments
    when (val tool = state.tool) {
        VideoTool.LOOK -> LookPanel(
            edit = EditState(adjustments = adjustments),
            lutLoaded = state.lut != null,
            luts = state.luts,
            // Adaptive presets add masks, which a video cannot use.
            userPresets = state.userPresets.filter { it.global },
            suggestions = null,
            analyzing = false,
            masksPack = false,
            findingAreas = false,
            onApplyPreset = viewModel::applyPreset,
            onSavePreset = { name, _ -> viewModel.savePreset(name) },
            onDeletePreset = viewModel::deletePreset,
            onRenamePreset = viewModel::renamePreset,
            onDuplicatePreset = viewModel::duplicatePreset,
            onImportLut = viewModel::importLut,
            onSelectLut = viewModel::selectLut,
            onDeleteLut = viewModel::deleteLut,
            onAmount = viewModel::setLookAmount,
            onAmountFinished = {},
            photoPresets = false,
        )
        VideoTool.TRIM -> TrimPanel(viewModel, state, seekTo, onPlayKept, onExport, canExport)
        else -> Column {
            val group = tool.group() ?: return@Column
            PanelHeader(tool.label(), edited = groupEdited(group, adjustments)) { viewModel.resetGroup(group) }
            AdjustmentPanel(
                group = group,
                adjustments = adjustments,
                onChange = viewModel::setParam,
                onChangeFinished = {},
                onReset = viewModel::resetParam,
                parameterIds = Params.forGroup(group).map { it.id }.filter { it in VideoAdjustments.parameterIds }.toSet(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TrimPanel(
    viewModel: VideoViewModel,
    state: VideoUiState,
    seekTo: (Long) -> Unit,
    onPlayKept: () -> Unit,
    onExport: () -> Unit,
    canExport: Boolean,
) {
    val duration = state.durationMs.coerceAtLeast(1)
    val range = state.edit.range(duration)
    // The slider moves freely while dragged; the kept part is clamped when it is saved.
    var dragging by remember { mutableStateOf<ClosedFloatingPointRange<Float>?>(null) }
    var lastStart by remember { mutableFloatStateOf(range.first.toFloat()) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(stringResource(R.string.video_trim), style = MaterialTheme.typography.titleSmall)
        CompactRangeSlider(
            value = dragging ?: (range.first.toFloat()..range.last.toFloat()),
            onValueChange = { value ->
                dragging = value
                // Show the frame under the handle that moved.
                val moved = if (value.start != lastStart) value.start else value.endInclusive
                lastStart = value.start
                seekTo(moved.toLong())
            },
            onValueChangeFinished = {
                dragging?.let { viewModel.setTrim(it.start.toLong(), it.endInclusive.toLong()) }
                dragging = null
            },
            valueRange = 0f..duration.toFloat(),
        )
        val shown = dragging?.let { it.start.toLong()..it.endInclusive.toLong() } ?: range
        Row(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.video_trim_start, VideoTrim.format(shown.first)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Text(
                stringResource(R.string.video_trim_length, VideoTrim.format(shown.last - shown.first)),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Text(stringResource(R.string.video_trim_end, VideoTrim.format(shown.last)), style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.video_remove_audio), style = MaterialTheme.typography.bodyMedium)
                Text(
                    stringResource(R.string.video_remove_audio_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = state.edit.removeAudio, onCheckedChange = viewModel::setRemoveAudio)
        }
        Text(
            stringResource(R.string.video_trim_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onPlayKept, enabled = state.durationMs > 0) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.video_trim_play), modifier = Modifier.padding(start = 6.dp))
            }
            Button(onClick = onExport, enabled = canExport) {
                Icon(Icons.Outlined.Upload, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.video_export_kept), modifier = Modifier.padding(start = 6.dp))
            }
        }
        if (state.edit.startMs > 0 || state.edit.endMs != null) {
            TextButton(onClick = { viewModel.setTrim(0, duration) }) { Text(stringResource(R.string.video_trim_reset)) }
        }
    }
}

private fun VideoTool.label(): Int = when (this) {
    VideoTool.LOOK -> R.string.tool_look
    VideoTool.LIGHT -> R.string.tool_light
    VideoTool.COLOR -> R.string.tool_color
    VideoTool.DETAIL -> R.string.tool_detail
    VideoTool.EFFECTS -> R.string.tool_effects
    VideoTool.TRIM -> R.string.video_tool_trim
}

private const val POSITION_INTERVAL_MS = 50L
