// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Tonality
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.BuiltInLuts
import io.github.steve_linux.photograin.data.LutEntry
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.PresetTarget
import io.github.steve_linux.photograin.model.Suggestion
import io.github.steve_linux.photograin.model.SuggestionReason
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint

/**
 * Presets (recommended for the photo, built-in, adaptive and saved) and creative LUTs with
 * their strength.
 */
@Composable
fun LookPanel(
    edit: EditState,
    lutLoaded: Boolean,
    luts: List<LutEntry>,
    userPresets: List<Preset>,
    suggestions: List<Suggestion>?,
    analyzing: Boolean,
    masksPack: Boolean,
    findingAreas: Boolean,
    onApplyPreset: (Preset) -> Unit,
    onSavePreset: (String, Boolean) -> Unit,
    onDeletePreset: (Preset) -> Unit,
    onRenamePreset: (String, String) -> Unit,
    onDuplicatePreset: (String, String) -> Unit,
    onImportLut: (Uri) -> Unit,
    onSelectLut: (LutEntry?) -> Unit,
    onDeleteLut: (LutEntry) -> Unit,
    onAmount: (Float) -> Unit,
    onAmountFinished: () -> Unit,
    /** Suggestions and adaptive presets work with a photo's masks; a video shows neither. */
    photoPresets: Boolean = true,
    /** Imports Lightroom presets (.xmp, .lrtemplate); null hides the button. */
    onImportLightroom: ((List<Uri>) -> Unit)? = null,
) {
    val look = edit.adjustments.look
    // A preset is shown as active while the photo is exactly what it would produce.
    fun isActive(preset: Preset) = preset.isApplied(edit)
    val adaptiveUser = userPresets.filter { !it.global }
    val globalUser = userPresets.filter { it.global }
    val adaptive = Preset.ADAPTIVE + adaptiveUser
    val targets = PresetTarget.entries.filter { t -> adaptive.any { it.target == t } }
    var target by rememberSaveable { mutableStateOf(PresetTarget.SUBJECT) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var naming by rememberSaveable { mutableStateOf(false) }
    var morePack by rememberSaveable { mutableStateOf(false) }
    // .cube files have no registered MIME type, so the picker has to offer every file.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportLut(uri)
    }
    // Neither .xmp nor .lrtemplate has a MIME type every file manager knows, so every file is offered.
    val lightroomPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) onImportLightroom?.invoke(uris)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .panelHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (photoPresets) {
            SectionTitle(R.string.look_suggested)
            if (analyzing || suggestions == null) {
                Text(
                    stringResource(R.string.look_analyzing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(bottom = 4.dp))
            } else {
                ChipRow {
                    for (suggestion in suggestions) {
                        val preset = suggestion.preset ?: continue
                        FilterChip(
                            selected = isActive(preset),
                            onClick = { onApplyPreset(preset) },
                            leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(18.dp)) },
                            label = {
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    Text(stringResource(presetLabel(preset.builtIn)))
                                    Text(
                                        stringResource(reasonLabel(suggestion.reason)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                        )
                    }
                }
            }
            if (findingAreas) {
                Text(
                    stringResource(R.string.look_finding_areas),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }

        SectionTitle(R.string.look_presets)
        ChipRow {
            for (preset in Preset.BUILT_IN) {
                FilterChip(
                    selected = isActive(preset),
                    onClick = { onApplyPreset(preset) },
                    label = { Text(stringResource(presetLabel(preset.builtIn))) },
                )
            }
            for (preset in globalUser) {
                FilterChip(
                    selected = isActive(preset), onClick = { onApplyPreset(preset) },
                    label = { Text(preset.name) },
                )
            }
            AssistChip(
                onClick = { naming = true },
                label = { Text(stringResource(R.string.look_save_preset)) },
                leadingIcon = { Icon(Icons.Outlined.Add, null, Modifier.size(18.dp)) },
            )
            if (onImportLightroom != null) AssistChip(
                onClick = { lightroomPicker.launch(arrayOf("*/*")) },
                label = { Text(stringResource(R.string.look_import_lightroom)) },
                leadingIcon = { Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp)) },
            )
        }

        if (userPresets.isNotEmpty()) TextButton(onClick = { managing = true }) {
            Text(stringResource(R.string.preset_manage))
        }

        if (photoPresets) {
            SectionTitle(R.string.look_adaptive)
            Text(
                stringResource(R.string.look_adaptive_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp),
            )
            val shown = if (target in targets) target else targets.firstOrNull()
            ChipRow {
                for (t in targets) {
                    FilterChip(
                        selected = t == shown,
                        onClick = { target = t },
                        leadingIcon = { Icon(targetIcon(t), null, Modifier.size(18.dp)) },
                        label = { Text(stringResource(targetLabel(t))) },
                    )
                }
            }
            ChipRow {
                for (preset in adaptive.filter { it.target == shown }) {
                    FilterChip(
                        selected = isActive(preset),
                        enabled = masksPack || shown?.needsPack != true,
                        onClick = { onApplyPreset(preset) },
                        label = { Text(preset.builtIn?.let { stringResource(presetLabel(it)) } ?: preset.name) },
                    )
                }
            }
            if (shown?.needsPack == true && !masksPack) {
                Text(
                    stringResource(R.string.look_pack_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }

        SectionTitle(R.string.look_lut)
        ChipRow {
            FilterChip(
                selected = look.lutId == null,
                onClick = { onSelectLut(null) },
                label = { Text(stringResource(R.string.look_none)) },
            )
            for (entry in luts.filter { it.builtIn }) {
                // Named from the resources here, not from the entry: the list is read once per
                // screen and would keep the old language when the user switches it.
                val name = BuiltInLuts.byId(entry.id)?.let { stringResource(it.name) } ?: entry.name
                FilterChip(
                    selected = look.lutId == entry.id,
                    onClick = { onSelectLut(entry.copy(name = name)) },
                    label = { Text(name) },
                )
            }
            for (entry in luts.filterNot { it.builtIn }) {
                InputChip(
                    selected = look.lutId == entry.id,
                    onClick = { onSelectLut(entry) },
                    label = { Text(entry.name) },
                    trailingIcon = {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.look_delete, entry.name),
                            modifier = Modifier.size(18.dp).clickableIcon { onDeleteLut(entry) },
                        )
                    },
                )
            }
            AssistChip(
                onClick = { picker.launch(arrayOf("*/*")) },
                label = { Text(stringResource(R.string.look_import_lut)) },
                leadingIcon = { Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp)) },
            )
            AssistChip(
                onClick = { morePack = true },
                label = { Text(stringResource(R.string.look_more_luts)) },
                leadingIcon = { Icon(Icons.Outlined.Download, null, Modifier.size(18.dp)) },
            )
        }

        if (look.lutId != null) {
            if (!lutLoaded) {
                Text(
                    stringResource(R.string.look_lut_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            ParamSlider(
                label = stringResource(R.string.look_amount),
                help = helpFor(R.string.look_amount),
                value = look.amount,
                range = 0f..1f,
                display = "${(look.amount * 100).toInt()}%",
                onChange = onAmount,
                onChangeFinished = onAmountFinished,
                onReset = { onAmount(1f); onAmountFinished() },
            )
        }
    }

    if (morePack) {
        val context = LocalContext.current
        AlertDialog(
            onDismissRequest = { morePack = false },
            title = { Text(stringResource(R.string.look_more_luts_title)) },
            text = { Text(stringResource(R.string.look_more_luts_body)) },
            confirmButton = {
                TextButton(onClick = {
                    morePack = false
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(BuiltInLuts.PACK_URL)))
                    } catch (_: ActivityNotFoundException) {
                    }
                }) { Text(stringResource(R.string.look_more_luts_download)) }
            },
            dismissButton = {
                TextButton(onClick = { morePack = false; picker.launch(arrayOf("*/*")) }) {
                    Text(stringResource(R.string.look_more_luts_import))
                }
            },
        )
    }

    if (managing) PresetManagerDialog(userPresets, onRenamePreset, onDuplicatePreset, onDeletePreset) { managing = false }

    if (naming) {
        var name by rememberSaveable { mutableStateOf("") }
        val adaptableMasks = edit.masks.count { it.enabled && Preset.adaptable(it) != null }
        var withMasks by rememberSaveable { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { naming = false },
            title = { Text(stringResource(R.string.look_save_preset)) },
            text = {
                Column {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it.take(40) },
                        label = { Text(stringResource(R.string.look_preset_name)) },
                        singleLine = true,
                    )
                    if (adaptableMasks > 0) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                            Checkbox(checked = withMasks, onCheckedChange = { withMasks = it })
                            Text(stringResource(R.string.look_save_with_masks, adaptableMasks))
                        }
                        Text(
                            stringResource(R.string.look_save_with_masks_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = { naming = false; onSavePreset(name, adaptableMasks > 0 && withMasks) }) {
                    Text(stringResource(R.string.look_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { naming = false }) { Text(stringResource(R.string.look_cancel)) }
            },
        )
    }
}

@Composable
private fun SectionTitle(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

private fun Modifier.clickableIcon(onClick: () -> Unit) = clickable(onClick = onClick)

@StringRes
private fun reasonLabel(reason: SuggestionReason): Int = when (reason) {
    SuggestionReason.SKY -> R.string.reason_sky
    SuggestionReason.SUNSET -> R.string.reason_sunset
    SuggestionReason.PORTRAIT -> R.string.reason_portrait
    SuggestionReason.CLOSE_UP -> R.string.reason_close_up
    SuggestionReason.GREENERY -> R.string.reason_greenery
    SuggestionReason.DARK -> R.string.reason_dark
    SuggestionReason.FLAT -> R.string.reason_flat
    SuggestionReason.DULL -> R.string.reason_dull
    SuggestionReason.COLORLESS -> R.string.reason_colorless
    SuggestionReason.HARSH -> R.string.reason_harsh
    SuggestionReason.WARM_CAST -> R.string.reason_warm_cast
    SuggestionReason.COOL_CAST -> R.string.reason_cool_cast
    SuggestionReason.ANY -> R.string.reason_any
}

@StringRes
private fun targetLabel(target: PresetTarget): Int = when (target) {
    PresetTarget.SUBJECT -> R.string.target_subject
    PresetTarget.SKY -> R.string.target_sky
    PresetTarget.BACKGROUND -> R.string.target_background
    PresetTarget.PEOPLE -> R.string.target_people
    PresetTarget.LANDSCAPE -> R.string.target_landscape
    PresetTarget.RANGE -> R.string.target_range
}

private fun targetIcon(target: PresetTarget): ImageVector = when (target) {
    PresetTarget.SUBJECT -> Icons.Outlined.Person
    PresetTarget.SKY -> Icons.Outlined.Cloud
    PresetTarget.BACKGROUND -> Icons.Outlined.BlurOn
    PresetTarget.PEOPLE -> Icons.Outlined.Face
    PresetTarget.LANDSCAPE -> Icons.Outlined.Landscape
    PresetTarget.RANGE -> Icons.Outlined.Tonality
}

@StringRes
internal fun presetLabel(key: String?): Int = when (key) {
    "bright" -> R.string.preset_bright
    "clear" -> R.string.preset_clear
    "subject_pop" -> R.string.preset_subject_pop
    "subject_light" -> R.string.preset_subject_light
    "subject_warm" -> R.string.preset_subject_warm
    "sky_blue" -> R.string.preset_sky_blue
    "sky_dramatic" -> R.string.preset_sky_dramatic
    "sky_sunset" -> R.string.preset_sky_sunset
    "background_blur" -> R.string.preset_background_blur
    "background_dark" -> R.string.preset_background_dark
    "background_muted" -> R.string.preset_background_muted
    "background_bw" -> R.string.preset_background_bw
    "skin_smooth" -> R.string.preset_skin_smooth
    "skin_glow" -> R.string.preset_skin_glow
    "eyes_bright" -> R.string.preset_eyes_bright
    "teeth_white" -> R.string.preset_teeth_white
    "hair_shine" -> R.string.preset_hair_shine
    "lips_color" -> R.string.preset_lips_color
    "water_clear" -> R.string.preset_water_clear
    "greenery" -> R.string.preset_greenery
    "mountains_detail" -> R.string.preset_mountains_detail
    "architecture_crisp" -> R.string.preset_architecture_crisp
    "vivid" -> R.string.preset_vivid
    "warm" -> R.string.preset_warm
    "cool" -> R.string.preset_cool
    "soft" -> R.string.preset_soft
    "film" -> R.string.preset_film
    "bw" -> R.string.preset_bw
    "bw_contrast" -> R.string.preset_bw_contrast
    else -> R.string.preset_natural
}
