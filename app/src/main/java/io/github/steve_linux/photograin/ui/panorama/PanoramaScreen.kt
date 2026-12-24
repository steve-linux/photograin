// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.panorama

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.PanoramaStitcher
import io.github.steve_linux.photograin.model.PanoProblem
import io.github.steve_linux.photograin.model.PanoProjection
import io.github.steve_linux.photograin.model.PanoramaPlan
import io.github.steve_linux.photograin.ui.home.RecentThumbnail

/**
 * Stitches the picked shots: aligns them, previews the panorama in the chosen projection, then
 * hands the saved panorama to [onStitched] so it opens in the editor.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PanoramaScreen(viewModel: PanoramaViewModel, onClose: () -> Unit, onStitched: (Uri) -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        viewModel.saveTo(uri)
    }
    LaunchedEffect(state.askDestination) {
        state.askDestination?.let { saveAs.launch(it) }
    }
    val saveDngAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/x-adobe-dng")) { uri ->
        viewModel.saveDngTo(uri)
    }
    LaunchedEffect(state.askDngDestination) {
        state.askDngDestination?.let { saveDngAs.launch(it) }
    }
    LaunchedEffect(state.saved) {
        state.saved?.let(onStitched)
    }
    BackHandler(onBack = { if (state.running) viewModel.cancel() else onClose() })
    val view = LocalView.current
    DisposableEffect(state.running) {
        view.keepScreenOn = state.running
        onDispose { view.keepScreenOn = false }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.pano_title, state.uris.size)) },
                navigationIcon = {
                    IconButton(onClick = onClose, enabled = !state.running || !state.aligned) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val preview = state.preview
                if (state.aligned && preview != null) {
                    val image = remember(preview) { preview.asImageBitmap() }
                    Image(
                        image,
                        contentDescription = stringResource(R.string.pano_preview),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(12.dp),
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(88.dp),
                        contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(state.uris, key = { it.toString() }) { uri -> RecentThumbnail(uri, onClick = {}) }
                    }
                }
                if (state.previewing && !state.running) CircularProgressIndicator()
            }

            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!state.aligned) {
                    Text(
                        stringResource(R.string.pano_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.aligned && state.usedCount >= 2) {
                    ProjectionPicker(state, viewModel::setProjection)
                    Text(
                        stringResource(
                            when (state.projection) {
                                PanoProjection.SPHERICAL -> R.string.pano_spherical_body
                                PanoProjection.CYLINDRICAL -> R.string.pano_cylindrical_body
                                PanoProjection.PERSPECTIVE -> R.string.pano_perspective_body
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(stringResource(R.string.pano_crop), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                stringResource(R.string.pano_crop_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = state.crop, onCheckedChange = viewModel::setCrop, enabled = !state.running)
                    }
                    if (state.allRaw) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                Text(stringResource(R.string.pano_dng), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    stringResource(R.string.pano_dng_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(checked = state.saveDng, onCheckedChange = viewModel::setSaveDng, enabled = !state.running)
                        }
                    }
                }

                val message: String? = when {
                    state.problem == PanoProblem.TOO_FEW -> stringResource(R.string.pano_too_few, PanoramaPlan.MIN_FRAMES)
                    state.problem == PanoProblem.TOO_MANY -> stringResource(R.string.pano_too_many, PanoramaPlan.MAX_FRAMES)
                    state.problem == PanoProblem.DIFFERENT_SHAPES -> stringResource(R.string.pano_different_shapes)
                    state.error == PanoError.UNREADABLE -> stringResource(R.string.hdr_unreadable)
                    state.error == PanoError.NO_OVERLAP -> stringResource(R.string.pano_no_overlap)
                    state.error == PanoError.OUT_OF_MEMORY -> stringResource(R.string.pano_out_of_memory)
                    state.error == PanoError.FAILED -> stringResource(R.string.pano_failed)
                    state.error == PanoError.SAVE_FAILED -> stringResource(R.string.msg_export_failed)
                    state.error == PanoError.DNG_FAILED -> stringResource(R.string.pano_dng_failed)
                    else -> null
                }
                if (message != null) {
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                } else if (state.aligned && !state.running) {
                    if (state.leftOut > 0) {
                        Text(
                            stringResource(R.string.pano_left_out, state.leftOut),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    if (state.megapixels > 0f) {
                        Text(
                            stringResource(
                                if (state.reduced) R.string.pano_size_reduced else R.string.pano_size,
                                state.usedCount,
                                state.megapixels,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                if (state.running) {
                    val stage = when (state.stage) {
                        PanoramaStitcher.Stage.DECODE -> R.string.hdr_stage_decode
                        PanoramaStitcher.Stage.ALIGN -> R.string.pano_stage_align
                        PanoramaStitcher.Stage.DNG -> R.string.pano_stage_dng
                        else -> R.string.pano_stage_blend
                    }
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(stage), modifier = Modifier.weight(1f))
                        OutlinedButton(onClick = viewModel::cancel) { Text(stringResource(R.string.look_cancel)) }
                    }
                } else if (state.aligned) {
                    Button(
                        onClick = viewModel::stitch,
                        enabled = state.canStitch,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    ) { Text(stringResource(R.string.pano_stitch)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProjectionPicker(state: PanoUiState, onPick: (PanoProjection) -> Unit) {
    val options = listOf(
        PanoProjection.SPHERICAL to R.string.pano_spherical,
        PanoProjection.CYLINDRICAL to R.string.pano_cylindrical,
        PanoProjection.PERSPECTIVE to R.string.pano_perspective,
    )
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, (projection, label) ->
            SegmentedButton(
                selected = state.projection == projection,
                onClick = { onPick(projection) },
                enabled = !state.running && (projection != PanoProjection.PERSPECTIVE || state.perspectiveFits),
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(stringResource(label), maxLines = 1) }
        }
    }
}
