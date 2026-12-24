// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoFixOff
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Gesture
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Background
import io.github.steve_linux.photograin.model.DepthRange
import io.github.steve_linux.photograin.model.LocalAdjustment
import io.github.steve_linux.photograin.model.LocalParamSpec
import io.github.steve_linux.photograin.model.ColorGrade
import io.github.steve_linux.photograin.model.Curves
import io.github.steve_linux.photograin.model.LocalParams
import io.github.steve_linux.photograin.model.Mask
import io.github.steve_linux.photograin.model.MaskOperation
import io.github.steve_linux.photograin.model.MaskRange
import io.github.steve_linux.photograin.model.MaskType
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.SceneRegion
import io.github.steve_linux.photograin.model.RangeType
import java.util.Locale
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint

/**
 * Local adjustments: the list of masks, and the controls of the selected one. A subject mask
 * waits for [findingSubject], or for [selectingObject] once an object is tapped; any mask can
 * cut the photo out with [onBackground].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LocalPanel(
    masks: List<LocalAdjustment>,
    selected: Int?,
    selectedPart: Int,
    onSelectPart: (Int) -> Unit,
    onAddPart: (MaskType, MaskOperation) -> Unit,
    onDeletePart: () -> Unit,
    onMovePart: (Int) -> Unit,
    onRename: (String) -> Unit,
    /** Saves the selected mask as an adaptive preset with the name given. */
    onSaveAsPreset: (String) -> Unit = {},
    onEnabled: (Boolean) -> Unit,
    showMask: Boolean,
    onAdd: (MaskType) -> Unit,
    onSelect: (Int?) -> Unit,
    onDelete: (Int) -> Unit,
    /** Duplicates the mask at the index, naming the copy (blank for the automatic name). */
    onDuplicate: (Int, String) -> Unit,
    onParam: (LocalParamSpec, Float) -> Unit,
    onResetParam: (LocalParamSpec) -> Unit,
    /** Live change of the selected mask's own tone curve; [onChangeFinished] commits it. */
    onCurves: (Curves) -> Unit,
    /** Live change of the selected mask's own color grading; [onChangeFinished] commits it. */
    onColorGrade: (ColorGrade) -> Unit = {},
    onShape: (Mask) -> Unit,
    onInvert: (Boolean) -> Unit,
    onShowMask: (Boolean) -> Unit,
    onChangeFinished: () -> Unit,
    brush: BrushSettings,
    onBrush: (BrushSettings) -> Unit,
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
    findingSubject: Boolean,
    findingSky: Boolean,
    findingRegions: Boolean,
    selectingObject: Boolean,
    onClearObject: () -> Unit,
    onRemoveBackground: () -> Unit,
    onBlurBackground: () -> Unit,
    /** Adds a lens blur by depth; see EditorViewModel.blurByDepth. */
    onBlurByDepth: () -> Unit = {},
    findingDepth: Boolean = false,
    /** Whether the depth pack is installed, for depth masks. */
    depthPack: Boolean = true,
    onBackground: (Background, Int?) -> Unit,
    /** Picks a picture to put behind the subject; see EditorViewModel.setMaskBackgroundImage. */
    onBackgroundImage: (Uri) -> Unit = {},
    importingBackdrop: Boolean = false,
    placing: PlaceTarget? = null,
    onPlacing: (PlaceTarget?) -> Unit = {},
    onResetPlacement: (PlaceTarget) -> Unit = {},
) {
    var renaming by rememberSaveable(selected) { mutableStateOf(false) }
    var savingPreset by rememberSaveable(selected) { mutableStateOf(false) }
    var showNewMask by rememberSaveable(selected) { mutableStateOf(false) }
    // A mask made only to defocus opens on its blur slider, in the effects.
    var section by rememberSaveable(selected) {
        // A lens blur by depth keeps its controls with its focus, in the selection.
        mutableStateOf(masks.getOrNull(selected ?: -1)?.let { if (it.onlyBlurs && !it.isDepthBlur) 3 else 0 } ?: 0)
    }
    val activeSection = if (selected == null) 0 else section
    Column(Modifier.fillMaxWidth().panelHeight()) {
        if (selected != null) {
            WorkspaceModeTabs(
                listOf(R.string.panel_selection, R.string.tool_light, R.string.tool_color, R.string.tool_effects, R.string.mode_curves),
                activeSection,
            ) {
                if (it != 0) onPicking(false)
                section = it
            }
        }
        key(activeSection) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            ) {
                Row(Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    masks.forEachIndexed { i, local ->
                        FilterChip(
                            selected = i == selected,
                            onClick = { onSelect(if (i == selected) null else i) },
                            label = { Text(local.name.ifBlank { stringResource(maskName(local.mask.type), typeNumber(masks.map { it.mask.type }, i)) }) },
                            trailingIcon = if (!local.enabled) ({ Text(stringResource(R.string.mask_off)) }) else null,
                        )
                    }
                }
                if (activeSection == 0 && selected != null) {
                    TextButton(onClick = { showNewMask = !showNewMask }) { Text(stringResource(R.string.mask_new)) }
                }
                if (activeSection == 0 && (selected == null || showNewMask)) {
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val canAdd = masks.size < LocalAdjustment.MAX
                        for (type in MaskType.entries) {
                            AssistChip(
                                enabled = canAdd,
                                onClick = { onAdd(type) },
                                label = { Text(stringResource(addLabel(type))) },
                                leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, Modifier.size(18.dp)) },
                            )
                        }
                        // The quickest way to a cutout: the subject, with the background made transparent.
                        AssistChip(
                            enabled = canAdd,
                            onClick = onRemoveBackground,
                            label = { Text(stringResource(R.string.local_remove_background)) },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null, Modifier.size(18.dp)) },
                        )
                        // A portrait look in one step: everything but the subject, defocused.
                        AssistChip(
                            enabled = canAdd,
                            onClick = onBlurBackground,
                            label = { Text(stringResource(R.string.local_blur_background)) },
                            leadingIcon = { Icon(Icons.Outlined.BlurOn, contentDescription = null, Modifier.size(18.dp)) },
                        )
                        // Defocus by distance: sharp at the focus, softer in front and behind.
                        AssistChip(
                            enabled = canAdd,
                            onClick = onBlurByDepth,
                            label = { Text(stringResource(R.string.local_blur_by_depth)) },
                            leadingIcon = { Icon(Icons.Outlined.CenterFocusStrong, contentDescription = null, Modifier.size(18.dp)) },
                        )
                    }
                }
                val index = selected?.takeIf { it in masks.indices }
                if (index == null) {
                    Text(
                        stringResource(if (masks.isEmpty()) R.string.local_hint_empty else R.string.local_hint_select),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                    return@Column
                }
                val whole = masks[index]
                val local = whole.copy(mask = whole.mask.selection(selectedPart))
                if (activeSection == 0) {
                    ComponentControls(whole.mask, selectedPart, onSelectPart, onAddPart, onDeletePart, onMovePart)
                }
                if (renaming) MaskNameDialog(whole.name, { renaming = false }) {
                    onRename(it)
                    renaming = false
                }
                if (savingPreset) {
                    MaskNameDialog(
                        whole.name, { savingPreset = false },
                        title = R.string.mask_save_preset, hint = R.string.mask_save_preset_hint, maxLength = 40,
                    ) {
                        if (it.isNotBlank()) onSaveAsPreset(it)
                        savingPreset = false
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = whole.enabled, onCheckedChange = onEnabled)
                    Text(stringResource(if (whole.enabled) R.string.mask_enabled else R.string.mask_disabled), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    IconButton(enabled = Preset.adaptable(whole) != null, onClick = { savingPreset = true }) {
                        Icon(Icons.Outlined.BookmarkAdd, stringResource(R.string.mask_save_preset))
                    }
                    IconButton(onClick = { renaming = true }) {
                        Icon(Icons.Outlined.Edit, stringResource(R.string.mask_rename))
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = local.mask.invert, onCheckedChange = onInvert)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.local_invert), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.weight(1f))
                    // Highlighted while the mask is shown, like the split view button.
                    IconToggleButton(checked = showMask, onCheckedChange = onShowMask) {
                        Icon(Icons.Outlined.Visibility, contentDescription = stringResource(R.string.local_show_mask))
                    }
                    // A named mask's copy is "<name> copy"; an unnamed one gets the next number of its type.
                    val copyName = if (whole.name.isBlank()) "" else stringResource(R.string.mask_copy_name, whole.name)
                    IconButton(enabled = masks.size < LocalAdjustment.MAX, onClick = { onDuplicate(index, copyName.take(60)) }) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = stringResource(R.string.mask_duplicate))
                    }
                    IconButton(onClick = { onDelete(index) }) {
                        Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.local_delete))
                    }
                }
                if (activeSection == 0) {
                    if (local.mask.type == MaskType.SKY && findingSky) {
                        Text(stringResource(R.string.local_finding_sky), style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                    }
                    if (local.mask.type == MaskType.SKY) {
                        Text(
                            stringResource(R.string.local_hint_sky),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                    val regions = SceneRegion.of(local.mask.type)
                    if (regions.isNotEmpty()) {
                        RegionPicker(regions, local.mask.sceneRegion) {
                            onShape(local.mask.copy(region = it))
                            onChangeFinished()
                        }
                        if (findingRegions) {
                            Text(
                                stringResource(R.string.local_finding_regions),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                        }
                    }
                    if (local.mask.type == MaskType.DEPTH) {
                        DepthSection(local, whole.isDepthBlur && selectedPart == 0, findingDepth, depthPack, onShape, onParam, onChangeFinished)
                    }
                    val tapped = local.mask.points.isNotEmpty() && local.mask.type == MaskType.SUBJECT
                    if (local.mask.type == MaskType.SUBJECT && (if (tapped) selectingObject else findingSubject)) {
                        Text(
                            stringResource(if (tapped) R.string.local_selecting_object else R.string.local_finding_subject),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
                    }
                    if (LocalAdjustment.usesRaster(local.mask.type)) {
                        if (tapped) {
                            TextButton(onClick = onClearObject) { Text(stringResource(R.string.local_clear_object)) }
                        } else if (local.mask.strokes.isEmpty()) {
                            Text(
                                stringResource(when {
                                    local.mask.type == MaskType.SUBJECT -> R.string.local_hint_subject
                                    local.mask.type == MaskType.DEPTH -> R.string.local_hint_depth_brush
                                    regions.isNotEmpty() -> R.string.local_hint_region
                                    else -> R.string.local_hint_brush
                                }),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }
                        Row(Modifier.horizontalScrollWithHint(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = !brush.erase,
                                onClick = { onBrush(brush.copy(erase = false)) },
                                label = { Text(stringResource(R.string.brush_paint)) },
                                leadingIcon = { Icon(Icons.Outlined.Brush, contentDescription = null, Modifier.size(18.dp)) },
                            )
                            FilterChip(
                                selected = brush.erase,
                                onClick = { onBrush(brush.copy(erase = true)) },
                                label = { Text(stringResource(R.string.brush_erase)) },
                                leadingIcon = { Icon(Icons.Outlined.AutoFixOff, contentDescription = null, Modifier.size(18.dp)) },
                            )
                            FilterChip(
                                selected = brush.lasso,
                                onClick = { onBrush(brush.copy(lasso = !brush.lasso)) },
                                label = { Text(stringResource(R.string.brush_lasso)) },
                                leadingIcon = { Icon(Icons.Outlined.Gesture, contentDescription = null, Modifier.size(18.dp)) },
                            )
                        }
                        if (brush.lasso) {
                            // The lasso fills what it surrounds: size and hardness do not apply.
                            Text(
                                stringResource(R.string.brush_lasso_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp),
                            )
                        } else {
                            ParamSlider(
                                label = stringResource(R.string.brush_size),
                                help = helpFor(R.string.brush_size),
                                value = brush.size,
                                range = 0f..1f,
                                display = "${Math.round(brush.size * 100)}",
                                onChange = { onBrush(brush.copy(size = it)) },
                                onChangeFinished = {},
                                onReset = { onBrush(brush.copy(size = BrushSettings().size)) },
                            )
                            ParamSlider(
                                label = stringResource(R.string.brush_hardness),
                                help = helpFor(R.string.brush_hardness),
                                value = brush.hardness,
                                range = 0f..1f,
                                display = "${Math.round(brush.hardness * 100)}",
                                onChange = { onBrush(brush.copy(hardness = it)) },
                                onChangeFinished = {},
                                onReset = { onBrush(brush.copy(hardness = BrushSettings().hardness)) },
                            )
                        }
                    }
                    if (local.mask.type == MaskType.RADIAL) {
                        ParamSlider(
                            label = stringResource(R.string.local_feather),
                            help = helpFor(R.string.local_feather),
                            value = local.mask.feather,
                            range = 0f..1f,
                            display = "${Math.round(local.mask.feather * 100)}",
                            onChange = { onShape(local.mask.copy(feather = it)) },
                            onChangeFinished = onChangeFinished,
                            onReset = {
                                onShape(local.mask.copy(feather = Mask().feather))
                                onChangeFinished()
                            },
                        )
                    }
                    BackgroundSection(local, onBackground, onBackgroundImage, importingBackdrop, placing, onPlacing, onResetPlacement)
                    RangeSection(local.mask, onShape, onChangeFinished, picking, onPicking)
                }
                if (activeSection == 4) {
                    Text(
                        stringResource(R.string.local_curve_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    CurvesPanel(whole.curves, onCurves, onChangeFinished)
                }
                val ids = when (activeSection) {
                    1 -> listOf("exposure", "contrast", "highlights", "shadows", "whites", "blacks")
                    2 -> listOf("temperature", "tint", "vibrance", "saturation")
                    3 -> listOf("texture", "clarity", "dehaze", "sharpness", "noise", "moire", "blur")
                    else -> emptyList()
                }
                for (spec in ids.map { id -> LocalParams.all.single { it.id == id } }) {
                    val value = spec.get(local)
                    ParamSlider(
                        label = stringResource(paramLabel(spec.id)),
                        help = localHelp(spec.id) ?: helpFor(paramLabel(spec.id)),
                        value = value,
                        range = spec.min..spec.max,
                        display = formatLocal(spec, value),
                        onChange = { onParam(spec, it) },
                        onChangeFinished = onChangeFinished,
                        onReset = { onResetParam(spec) },
                    )
                }
                if (activeSection == 2) {
                    Text(
                        stringResource(R.string.mode_grading),
                        Modifier.padding(top = 8.dp),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        stringResource(R.string.local_grade_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ColorGradeControls(whole.colorGrade, onColorGrade, onChangeFinished)
                }
            }
        }
    }
}

/** Help for the mask sliders that work differently from their global namesake. */
private fun localHelp(id: String): Int? = when (id) {
    "sharpness" -> R.string.help_local_sharpness
    "noise" -> R.string.help_local_noise
    else -> null
}

private fun formatLocal(spec: LocalParamSpec, value: Float): String {
    val shown = value * spec.displayScale
    return if (spec.decimals == 0) {
        val n = Math.round(shown)
        if (n > 0 && spec.min < 0f) "+$n" else "$n"
    } else {
        String.format(Locale.getDefault(), if (shown > 0) "+%.${spec.decimals}f" else "%.${spec.decimals}f", shown)
    }
}

/** Cuts the photo out along the mask: outside it, transparency or a color. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BackgroundSection(
    local: LocalAdjustment,
    onBackground: (Background, Int?) -> Unit,
    onBackgroundImage: (Uri) -> Unit,
    importing: Boolean,
    placing: PlaceTarget?,
    onPlacing: (PlaceTarget?) -> Unit,
    onResetPlacement: (PlaceTarget) -> Unit,
) {
    // The system photo picker: no permission needed, and the picture is copied into the app.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onBackgroundImage(uri)
    }
    fun pickPhoto() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    Text(
        stringResource(R.string.background_title),
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 8.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (b in Background.entries) {
            FilterChip(
                selected = local.background == b,
                onClick = {
                    // A photo background needs a picture: the first time, choose one.
                    if (b == Background.IMAGE && local.backgroundImage == null) pickPhoto() else onBackground(b, null)
                },
                label = { Text(stringResource(backgroundLabel(b))) },
            )
        }
    }
    when (local.background) {
        Background.KEEP -> Unit
        Background.TRANSPARENT -> Text(
            stringResource(R.string.background_transparent_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Background.COLOR -> ColorRow(local.backgroundColor) { onBackground(Background.COLOR, it) }
        Background.IMAGE -> Column {
            Text(
                stringResource(R.string.background_image_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AssistChip(
                onClick = { pickPhoto() },
                enabled = !importing,
                label = { Text(stringResource(R.string.background_image_change)) },
                leadingIcon = { Icon(Icons.Outlined.Image, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
    }
    if (importing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
    if (local.background != Background.KEEP) PlacementSection(local, placing, onPlacing, onResetPlacement)
}

/**
 * Moving the cut-out subject, or the picture behind it, with gestures on the photo: one finger
 * moves it, two fingers also resize and turn it.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlacementSection(
    local: LocalAdjustment,
    placing: PlaceTarget?,
    onPlacing: (PlaceTarget?) -> Unit,
    onResetPlacement: (PlaceTarget) -> Unit,
) {
    val targets = if (local.background == Background.IMAGE) PlaceTarget.entries else listOf(PlaceTarget.SUBJECT)
    val active = placing?.takeIf { it in targets }
    Text(
        stringResource(R.string.place_title),
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 8.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (t in targets) {
            FilterChip(
                selected = active == t,
                onClick = { onPlacing(if (active == t) null else t) },
                label = { Text(stringResource(if (t == PlaceTarget.SUBJECT) R.string.place_subject else R.string.place_background)) },
                leadingIcon = { Icon(Icons.Outlined.OpenWith, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
        val moved = active != null &&
            !(if (active == PlaceTarget.SUBJECT) local.subjectPlacement else local.backgroundPlacement).isIdentity
        if (moved) {
            AssistChip(
                onClick = { onResetPlacement(active!!) },
                label = { Text(stringResource(R.string.place_reset)) },
            )
        }
    }
    Text(
        stringResource(if (active != null) R.string.place_hint_active else R.string.place_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun backgroundLabel(b: Background): Int = when (b) {
    Background.KEEP -> R.string.background_keep
    Background.TRANSPARENT -> R.string.background_transparent
    Background.COLOR -> R.string.background_color
    Background.IMAGE -> R.string.background_image
}

/** Narrows the mask to a brightness or color range; the color comes from a tap on the photo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RangeSection(
    mask: Mask,
    onShape: (Mask) -> Unit,
    onChangeFinished: () -> Unit,
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
) {
    val range = mask.range
    fun set(r: MaskRange) = onShape(mask.copy(range = r))
    Text(
        stringResource(R.string.range_title),
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.padding(top = 8.dp),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (type in RangeType.entries) {
            FilterChip(
                selected = range.type == type,
                onClick = {
                    set(range.copy(type = type))
                    onChangeFinished()
                    // A new color range starts by asking for its color.
                    onPicking(type == RangeType.COLOR && range.type != RangeType.COLOR)
                },
                label = { Text(stringResource(rangeLabel(type))) },
            )
        }
    }
    when (range.type) {
        RangeType.NONE -> Unit
        RangeType.LUMINANCE -> {
            ParamSlider(
                label = stringResource(R.string.range_low),
                help = helpFor(R.string.range_low),
                value = range.low,
                range = 0f..1f,
                display = "${Math.round(range.low * 100)}",
                onChange = { set(range.copy(low = it.coerceAtMost(range.high))) },
                onChangeFinished = onChangeFinished,
                onReset = { set(range.copy(low = MaskRange().low)); onChangeFinished() },
            )
            ParamSlider(
                label = stringResource(R.string.range_high),
                help = helpFor(R.string.range_high),
                value = range.high,
                range = 0f..1f,
                display = "${Math.round(range.high * 100)}",
                onChange = { set(range.copy(high = it.coerceAtLeast(range.low))) },
                onChangeFinished = onChangeFinished,
                onReset = { set(range.copy(high = MaskRange().high)); onChangeFinished() },
            )
            ParamSlider(
                label = stringResource(R.string.range_smooth),
                help = helpFor(R.string.range_smooth),
                value = range.smooth,
                range = 0f..1f,
                display = "${Math.round(range.smooth * 100)}",
                onChange = { set(range.copy(smooth = it)) },
                onChangeFinished = onChangeFinished,
                onReset = { set(range.copy(smooth = MaskRange().smooth)); onChangeFinished() },
            )
        }
        RangeType.COLOR -> {
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .background(Color.hsv(range.hue * 360f, 0.75f, 0.9f)),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    stringResource(if (picking) R.string.range_pick_hint else R.string.range_color),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                IconToggleButton(checked = picking, onCheckedChange = onPicking) {
                    Icon(Icons.Outlined.Colorize, contentDescription = stringResource(R.string.range_pick))
                }
            }
            ParamSlider(
                label = stringResource(R.string.range_tolerance),
                help = helpFor(R.string.range_tolerance),
                value = range.tolerance,
                range = 0f..1f,
                display = "${Math.round(range.tolerance * 100)}",
                onChange = { set(range.copy(tolerance = it)) },
                onChangeFinished = onChangeFinished,
                onReset = { set(range.copy(tolerance = MaskRange().tolerance)); onChangeFinished() },
            )
        }
    }
}

private fun rangeLabel(type: RangeType): Int = when (type) {
    RangeType.NONE -> R.string.range_none
    RangeType.LUMINANCE -> R.string.range_luminance
    RangeType.COLOR -> R.string.range_color_chip
}

/** Numbers each mask among those of its own type, so a "Linear 1" is followed by a "Radial 1", not a "Radial 2". */
internal fun typeNumber(types: List<MaskType>, index: Int): Int =
    types.take(index + 1).count { it == types[index] }

private fun maskName(type: MaskType): Int = when (type) {
    MaskType.LINEAR -> R.string.local_linear_n
    MaskType.RADIAL -> R.string.local_radial_n
    MaskType.BRUSH -> R.string.local_brush_n
    MaskType.FULL -> R.string.local_full_n
    MaskType.SUBJECT -> R.string.local_subject_n
    MaskType.SKY -> R.string.local_sky_n
    MaskType.PEOPLE -> R.string.local_people_n
    MaskType.LANDSCAPE -> R.string.local_landscape_n
    MaskType.DEPTH -> R.string.local_depth_n
}

private fun addLabel(type: MaskType): Int = when (type) {
    MaskType.LINEAR -> R.string.local_add_linear
    MaskType.RADIAL -> R.string.local_add_radial
    MaskType.BRUSH -> R.string.local_add_brush
    MaskType.FULL -> R.string.local_add_full
    MaskType.SUBJECT -> R.string.local_add_subject
    MaskType.SKY -> R.string.local_add_sky
    MaskType.PEOPLE -> R.string.local_add_people
    MaskType.LANDSCAPE -> R.string.local_add_landscape
    MaskType.DEPTH -> R.string.local_add_depth
}

private fun regionName(region: SceneRegion): Int = when (region) {
    SceneRegion.FACE_SKIN -> R.string.region_face_skin
    SceneRegion.BODY_SKIN -> R.string.region_body_skin
    SceneRegion.HAIR -> R.string.region_hair
    SceneRegion.CLOTHES -> R.string.region_clothes
    SceneRegion.EYES -> R.string.region_eyes
    SceneRegion.IRISES -> R.string.region_irises
    SceneRegion.EYEBROWS -> R.string.region_eyebrows
    SceneRegion.LIPS -> R.string.region_lips
    SceneRegion.TEETH -> R.string.region_teeth
    SceneRegion.WATER -> R.string.region_water
    SceneRegion.VEGETATION -> R.string.region_vegetation
    SceneRegion.MOUNTAINS -> R.string.region_mountains
    SceneRegion.ARCHITECTURE -> R.string.region_architecture
    SceneRegion.NATURAL_GROUND -> R.string.region_natural_ground
    SceneRegion.ARTIFICIAL_GROUND -> R.string.region_artificial_ground
}

/** What a people or landscape mask selects, one chip each; one is chosen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RegionPicker(regions: List<SceneRegion>, selected: SceneRegion?, onPick: (SceneRegion) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (region in regions) {
            FilterChip(selected = region == selected, onClick = { onPick(region) }, label = { Text(stringResource(regionName(region))) })
        }
    }
}

/** Keep the component picker collapsed until a combination operation is requested. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ComponentControls(
    mask: Mask,
    selected: Int,
    onSelect: (Int) -> Unit,
    onAdd: (MaskType, MaskOperation) -> Unit,
    onDelete: () -> Unit,
    onMove: (Int) -> Unit,
) {
    var operation by rememberSaveable { mutableStateOf<MaskOperation?>(null) }
    Row(Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected == 0, { onSelect(0) }, label = { Text(stringResource(R.string.mask_base)) })
        mask.parts.forEachIndexed { i, part ->
            FilterChip(selected == i + 1, { onSelect(i + 1) }, label = {
                val symbol = when (part.operation) {
                    MaskOperation.ADD -> "+ "
                    MaskOperation.SUBTRACT -> "− "
                    MaskOperation.INTERSECT -> "∩ "
                }
                Text(symbol + stringResource(maskName(part.mask.type), typeNumber(mask.parts.map { it.mask.type }, i)))
            })
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Wraps rather than running off the edge: "Interseca selezione" did not fit one row.
        FlowRow(Modifier.weight(1f)) {
            for (op in MaskOperation.entries) {
                TextButton(enabled = mask.parts.size < Mask.MAX_PARTS, onClick = { operation = if (operation == op) null else op }) {
                    Text(stringResource(when (op) {
                        MaskOperation.ADD -> R.string.mask_add_selection
                        MaskOperation.SUBTRACT -> R.string.mask_subtract_selection
                        MaskOperation.INTERSECT -> R.string.mask_intersect_selection
                    }))
                }
            }
        }
        if (selected > 0) IconButton(onClick = onDelete) {
            Icon(Icons.Outlined.Delete, stringResource(R.string.mask_delete_selection))
        }
    }
    if (selected > 0 && mask.parts.size > 1) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.mask_order), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            IconButton(enabled = selected > 1, onClick = { onMove(-1) }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.mask_move_before))
            }
            IconButton(enabled = selected < mask.parts.size, onClick = { onMove(1) }) {
                Icon(Icons.AutoMirrored.Outlined.ArrowForward, stringResource(R.string.mask_move_after))
            }
        }
    }
    operation?.let { op ->
        Row(Modifier.horizontalScrollWithHint(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (type in MaskType.entries.filter { it != MaskType.FULL }) {
                AssistChip(onClick = { onAdd(type, op); operation = null }, label = { Text(stringResource(addLabel(type))) })
            }
        }
    }
    if (mask.parts.isNotEmpty()) Text(
        stringResource(R.string.mask_components_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MaskNameDialog(
    initial: String,
    onDismiss: () -> Unit,
    @StringRes title: Int = R.string.mask_rename,
    @StringRes hint: Int = R.string.mask_name_hint,
    maxLength: Int = 60,
    onDone: (String) -> Unit,
) {
    var text by rememberSaveable { mutableStateOf(initial.take(maxLength)) }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            val keyboard = LocalSoftwareKeyboardController.current
            OutlinedTextField(
                value = text, onValueChange = { text = it.take(maxLength) }, singleLine = true,
                label = { Text(stringResource(R.string.mask_name)) },
                supportingText = { Text(stringResource(hint)) },
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { delay(150); focus.requestFocus(); keyboard?.show() }
        },
        confirmButton = { TextButton(onClick = { onDone(text) }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/**
 * The controls of a depth mask. A lens blur by depth ([blur]) is set by its focus: the
 * distance in focus, how deep the sharp zone is and how gradually the blur grows, plus how
 * strong the blur is; any other depth mask by the nearest and farthest distance it selects.
 * A tap on the photo moves the range to the depth tapped.
 */
private const val DEFAULT_FOCUS = 0.9f

@Composable
private fun DepthSection(
    local: LocalAdjustment,
    blur: Boolean,
    finding: Boolean,
    installed: Boolean,
    onShape: (Mask) -> Unit,
    onParam: (LocalParamSpec, Float) -> Unit,
    onChangeFinished: () -> Unit,
) {
    val range = local.mask.depth
    if (!installed) {
        Text(
            stringResource(R.string.local_depth_pack_missing),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(bottom = 4.dp),
        )
    } else if (finding) {
        Text(
            stringResource(R.string.local_finding_depth),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 8.dp))
    }
    Text(
        stringResource(if (blur) R.string.local_hint_depth_blur else R.string.local_hint_depth),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 4.dp),
    )
    fun set(value: DepthRange) = onShape(local.mask.copy(depth = value))
    fun percent(v: Float) = "${Math.round(v * 100)}"
    val lo = minOf(range.low, range.high)
    val hi = maxOf(range.low, range.high)
    if (blur) {
        val spec = LocalParams.all.first { it.id == "blur" }
        ParamSlider(
            label = stringResource(R.string.param_lens_blur),
            help = helpFor(R.string.param_lens_blur),
            value = local.blur,
            range = 0f..1f,
            display = percent(local.blur),
            onChange = { onParam(spec, it) },
            onChangeFinished = onChangeFinished,
            onReset = {
                onParam(spec, LocalAdjustment.BACKGROUND_BLUR)
                onChangeFinished()
            },
        )
        val width = hi - lo
        ParamSlider(
            label = stringResource(R.string.depth_focus),
            help = R.string.help_depth_focus,
            value = (lo + hi) / 2f,
            range = 0f..1f,
            display = percent((lo + hi) / 2f),
            onChange = { set(range.copy(low = lo, high = hi).focusedOn(it)) },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(low = lo, high = hi).focusedOn(DEFAULT_FOCUS))
                onChangeFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.depth_of_field),
            help = R.string.help_depth_of_field,
            value = width,
            range = 0f..1f,
            display = percent(width),
            onChange = { w ->
                val center = (lo + hi) / 2f
                set(range.copy(low = center - w / 2f, high = center + w / 2f).focusedOn(center))
            },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(low = 0f, high = DepthRange.FOCUS_WIDTH).focusedOn((lo + hi) / 2f))
                onChangeFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.depth_transition),
            help = R.string.help_depth_transition,
            value = range.feather,
            range = 0.02f..1f,
            display = percent(range.feather),
            onChange = { set(range.copy(feather = it)) },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(feather = DepthRange.BLUR_FEATHER))
                onChangeFinished()
            },
        )
    } else {
        ParamSlider(
            label = stringResource(R.string.depth_far),
            help = R.string.help_depth_far,
            value = lo,
            range = 0f..1f,
            display = percent(lo),
            onChange = { set(range.copy(low = it.coerceAtMost(hi), high = hi)) },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(low = DepthRange().low, high = hi).let { r -> r.copy(low = r.low.coerceAtMost(hi)) })
                onChangeFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.depth_near),
            help = R.string.help_depth_near,
            value = hi,
            range = 0f..1f,
            display = percent(hi),
            onChange = { set(range.copy(low = lo, high = it.coerceAtLeast(lo))) },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(low = lo, high = DepthRange().high))
                onChangeFinished()
            },
        )
        ParamSlider(
            label = stringResource(R.string.local_feather),
            help = R.string.help_depth_feather,
            value = range.feather,
            range = 0.02f..1f,
            display = percent(range.feather),
            onChange = { set(range.copy(feather = it)) },
            onChangeFinished = onChangeFinished,
            onReset = {
                set(range.copy(feather = DepthRange().feather))
                onChangeFinished()
            },
        )
    }
}
