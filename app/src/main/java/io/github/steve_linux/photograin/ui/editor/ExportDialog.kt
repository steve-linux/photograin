// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.os.SystemClock
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.AiUpscaler
import io.github.steve_linux.photograin.data.ExportFormat
import io.github.steve_linux.photograin.data.BuiltInExport
import io.github.steve_linux.photograin.data.ExportOptions
import io.github.steve_linux.photograin.data.ExportPreset
import io.github.steve_linux.photograin.data.ExportPresetStore
import io.github.steve_linux.photograin.data.ExportPresets
import io.github.steve_linux.photograin.data.MetadataGroup
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.ExportTemplates
import io.github.steve_linux.photograin.model.IptcInfo
import io.github.steve_linux.photograin.model.NameFields
import io.github.steve_linux.photograin.model.PxSize
import io.github.steve_linux.photograin.render.UltraHdr
import io.github.steve_linux.photograin.model.SharpenAmount
import io.github.steve_linux.photograin.model.SharpenTarget
import io.github.steve_linux.photograin.model.Signature
import io.github.steve_linux.photograin.model.SignaturePosition
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val SIZE_PRESETS = listOf<Int?>(null, 4096, 2048, 1080)
private val UPSCALE_FACTORS = listOf(2, 4)

@Composable
fun ExportDialog(
    initial: ExportOptions,
    sizeFor: (ExportOptions) -> PxSize?,
    onDismiss: () -> Unit,
    onExport: (ExportOptions) -> Unit,
    /** Whether the photo, or one of the photos, is edited in HDR: offers saving it as Ultra HDR. */
    hdr: Boolean = false,
) {
    var options by remember { mutableStateOf(initial) }
    val size = sizeFor(options)
    // An enlargement smaller than asked for was capped to keep the photo in memory.
    val limited = options.upscale > 1 && size != null &&
        sizeFor(options.copy(upscale = 1, maxLongEdge = null))?.let { size.longEdge < it.longEdge * options.upscale - 1 } == true

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ExportPresetPicker(options, onChange = { options = it })
                Spacer(Modifier.height(8.dp))
                ExportOptionsEditor(
                    options,
                    onChange = { options = it },
                    size = size,
                    upscaleLimited = limited,
                    hdr = hdr,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onExport(options) }) { Text(stringResource(R.string.export_action)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
    )
}

/** The built-in and saved export presets: tap one to apply it, or save the current options as a new one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExportPresetPicker(options: ExportOptions, onChange: (ExportOptions) -> Unit) {
    val context = LocalContext.current
    val store = remember { ExportPresetStore.get(context) }
    val saved by store.state.collectAsState()
    var naming by remember { mutableStateOf<String?>(null) }
    val selected = saved.firstOrNull { it.matches(options) }
    Text(stringResource(R.string.export_presets), style = MaterialTheme.typography.labelLarge)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (preset in ExportPresets.BUILT_IN + saved) {
            FilterChip(
                selected = preset.matches(options),
                onClick = { onChange(preset.applyTo(options)) },
                label = { Text(presetName(preset)) },
            )
        }
    }
    val signatureWord = stringResource(R.string.export_preset_signature)
    val fullSize = stringResource(R.string.export_size_full)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { naming = suggestedName(options, fullSize, signatureWord) }) {
            Text(stringResource(R.string.export_preset_save))
        }
        if (selected != null) {
            TextButton(onClick = { store.delete(selected.id) }) {
                Text(stringResource(R.string.export_preset_delete, selected.name))
            }
        }
    }
    naming?.let { name ->
        AlertDialog(
            onDismissRequest = { naming = null },
            title = { Text(stringResource(R.string.export_preset_save)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { naming = it.take(40) },
                    label = { Text(stringResource(R.string.export_preset_name)) },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = ExportPresets.cleanName(name).isNotEmpty(),
                    onClick = {
                        store.save(name, options)
                        naming = null
                    },
                ) { Text(stringResource(R.string.export_action)) }
            },
            dismissButton = { TextButton(onClick = { naming = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

@Composable
private fun presetName(preset: ExportPreset): String = when (preset.builtIn) {
    BuiltInExport.WEB -> stringResource(R.string.export_preset_web)
    BuiltInExport.SOCIAL -> stringResource(R.string.export_preset_social)
    BuiltInExport.PRINT -> stringResource(R.string.export_preset_print)
    null -> preset.name
}

/** A name that says what the options do, such as "JPEG 2048 + signature". */
private fun suggestedName(options: ExportOptions, fullSize: String, signature: String): String =
    "${options.format.label} ${options.maxLongEdge ?: fullSize}" + if (options.signature != null) " + $signature" else ""

/** Format, quality, size, color profile and metadata choices; also the defaults in the settings. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun ExportOptionsEditor(
    options: ExportOptions,
    onChange: (ExportOptions) -> Unit,
    modifier: Modifier = Modifier,
    size: PxSize? = null,
    /** Enlarging is offered per photo; the settings keep only a size limit as default. */
    allowUpscale: Boolean = true,
    upscaleLimited: Boolean = false,
    /** Shows the Ultra HDR choice, for photos edited in HDR. */
    hdr: Boolean = false,
) {
    val format = options.format
    val quality = options.quality.toFloat()
    val maxEdge = options.maxLongEdge
    val profile = options.colorProfile
    Column(modifier) {
        Text(stringResource(R.string.export_format), style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (f in ExportFormat.entries) {
                FilterChip(selected = format == f, onClick = { onChange(options.copy(format = f)) }, label = { Text(f.label) })
            }
        }
        if (hdr) UltraHdrChoice(options, onChange)
        if (format.deep) {
            Text(
                stringResource(R.string.export_tiff_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (format.lossy) {
            Spacer(Modifier.height(12.dp))
            val label = if (format == ExportFormat.JXL && quality.toInt() >= 100) {
                stringResource(R.string.export_quality_lossless)
            } else {
                stringResource(R.string.export_quality, quality.toInt())
            }
            Text(label, style = MaterialTheme.typography.labelLarge)
            CompactSlider(value = quality, onValueChange = { onChange(options.copy(quality = it.toInt())) }, valueRange = 50f..100f)
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.export_size), style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (preset in SIZE_PRESETS) {
                FilterChip(
                    selected = options.upscale == 1 && maxEdge == preset,
                    onClick = { onChange(options.copy(maxLongEdge = preset, upscale = 1)) },
                    label = { Text(preset?.let { "$it px" } ?: stringResource(R.string.export_size_full)) },
                )
            }
            if (allowUpscale) {
                for (factor in UPSCALE_FACTORS) {
                    FilterChip(
                        selected = options.upscale == factor,
                        onClick = { onChange(options.copy(maxLongEdge = null, upscale = factor)) },
                        label = { Text(stringResource(R.string.export_upscale, factor)) },
                    )
                }
            }
        }
        size?.let {
            Text(
                stringResource(R.string.export_dimensions, it.width, it.height),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (options.upscale > 1) {
            // Choosing an enlargement or its method shows the choices and the hint below the
            // chips, which in a long dialog fell off the bottom of the screen.
            val upscaleInfo = remember { BringIntoViewRequester() }
            LaunchedEffect(options.upscale, options.aiUpscale) { upscaleInfo.bringIntoView() }
            Column(Modifier.bringIntoViewRequester(upscaleInfo)) {
                if (AiUpscaler.available) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.export_upscale_method), style = MaterialTheme.typography.labelLarge)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !options.aiUpscale,
                            onClick = { onChange(options.copy(aiUpscale = false)) },
                            label = { Text(stringResource(R.string.export_upscale_bicubic)) },
                        )
                        FilterChip(
                            selected = options.aiUpscale,
                            onClick = { onChange(options.copy(aiUpscale = true)) },
                            label = { Text(stringResource(R.string.export_upscale_ai)) },
                        )
                    }
                }
                val ai = options.aiUpscale && AiUpscaler.available
                if (ai) {
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.export_upscale_denoise), style = MaterialTheme.typography.labelLarge)
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val labels = listOf(
                            R.string.export_upscale_denoise_low,
                            R.string.export_upscale_denoise_medium,
                            R.string.export_upscale_denoise_high,
                        )
                        for ((level, label) in AiUpscaler.DENOISE_LEVELS.zip(labels)) {
                            FilterChip(
                                selected = options.aiUpscaleDenoise == level,
                                onClick = { onChange(options.copy(aiUpscaleDenoise = level)) },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                }
                Text(
                    stringResource(if (ai) R.string.export_upscale_ai_hint else R.string.export_upscale_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (upscaleLimited) {
                    Text(
                        stringResource(R.string.export_upscale_limited),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.export_color_profile), style = MaterialTheme.typography.labelLarge)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in ColorProfile.entries) {
                FilterChip(selected = profile == p, onClick = { onChange(options.copy(colorProfile = p)) }, label = { Text(profileLabel(p)) })
            }
        }
        if (profile != ColorProfile.SRGB) {
            Text(
                stringResource(R.string.export_color_profile_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.export_keep_metadata), Modifier.weight(1f))
            Switch(checked = options.keepMetadata, onCheckedChange = { onChange(options.copy(keepMetadata = it)) })
        }
        if (options.keepMetadata) {
            // Location keeps its own flag so photos shared before this choice existed stay private.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (g in MetadataGroup.entries) {
                    val kept = g in options.keptGroups
                    FilterChip(
                        selected = kept,
                        onClick = {
                            onChange(
                                if (g == MetadataGroup.LOCATION) {
                                    options.copy(keepLocation = !kept)
                                } else {
                                    options.copy(dropped = if (kept) options.dropped + g else options.dropped - g)
                                },
                            )
                        },
                        label = { Text(stringResource(g.label)) },
                    )
                }
            }
            Text(
                stringResource(R.string.export_metadata_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(12.dp))
        SharpeningEditor(options, onChange)
        Spacer(Modifier.height(12.dp))
        IptcEditor(options.iptc) { onChange(options.copy(iptc = it)) }
        Spacer(Modifier.height(12.dp))
        SignatureEditor(options.signature) { onChange(options.copy(signature = it)) }
        Spacer(Modifier.height(12.dp))
        NameTemplateEditor(options, onChange)
    }
}

/** Ultra HDR on or off, with what this phone and the chosen format and profile will actually save. */
@Composable
private fun UltraHdrChoice(options: ExportOptions, onChange: (ExportOptions) -> Unit) {
    val jpeg = options.format == ExportFormat.JPEG
    if (jpeg) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.export_ultra_hdr), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Switch(
                checked = options.ultraHdr && UltraHdr.supported,
                enabled = UltraHdr.supported,
                onCheckedChange = { onChange(options.copy(ultraHdr = it)) },
            )
        }
    }
    val hint = when {
        !jpeg -> R.string.export_ultra_hdr_jpeg_only
        !UltraHdr.supported -> R.string.export_ultra_hdr_unsupported
        !options.ultraHdr -> R.string.export_ultra_hdr_off
        options.colorProfile == ColorProfile.ADOBE_RGB -> R.string.export_ultra_hdr_adobe
        else -> R.string.export_ultra_hdr_hint
    }
    Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SharpeningEditor(options: ExportOptions, onChange: (ExportOptions) -> Unit) {
    val sharpening = options.sharpening
    Text(stringResource(R.string.export_sharpening), style = MaterialTheme.typography.labelLarge)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (t in SharpenTarget.entries) {
            FilterChip(
                selected = sharpening.target == t,
                onClick = { onChange(options.copy(sharpening = sharpening.copy(target = t))) },
                label = { Text(stringResource(sharpenTargetLabel(t))) },
            )
        }
    }
    if (sharpening.enabled) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in SharpenAmount.entries) {
                FilterChip(
                    selected = sharpening.amount == a,
                    onClick = { onChange(options.copy(sharpening = sharpening.copy(amount = a))) },
                    label = { Text(stringResource(sharpenAmountLabel(a))) },
                )
            }
        }
        Text(
            stringResource(R.string.export_sharpening_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun IptcEditor(iptc: IptcInfo, onChange: (IptcInfo) -> Unit) {
    // Typed as text, so a comma can be typed before the next keyword; a preset's keywords replace it.
    var keywords by remember { mutableStateOf(iptc.keywords.joinToString(", ")) }
    LaunchedEffect(iptc.keywords) {
        if (IptcInfo.parseKeywords(keywords) != iptc.keywords) keywords = iptc.keywords.joinToString(", ")
    }
    Text(stringResource(R.string.export_iptc), style = MaterialTheme.typography.labelLarge)
    val field = Modifier.fillMaxWidth()
    OutlinedTextField(iptc.title, { onChange(iptc.copy(title = it)) }, field, label = { Text(stringResource(R.string.iptc_title)) }, singleLine = true)
    OutlinedTextField(iptc.caption, { onChange(iptc.copy(caption = it)) }, field, label = { Text(stringResource(R.string.iptc_caption)) }, maxLines = 4)
    OutlinedTextField(iptc.creator, { onChange(iptc.copy(creator = it)) }, field, label = { Text(stringResource(R.string.iptc_creator)) }, singleLine = true)
    OutlinedTextField(iptc.copyright, { onChange(iptc.copy(copyright = it)) }, field, label = { Text(stringResource(R.string.iptc_copyright)) }, singleLine = true)
    OutlinedTextField(
        keywords,
        {
            keywords = it
            onChange(iptc.copy(keywords = IptcInfo.parseKeywords(it)))
        },
        field,
        label = { Text(stringResource(R.string.iptc_keywords)) },
    )
    Text(
        stringResource(R.string.export_iptc_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SignatureEditor(signature: Signature?, onChange: (Signature?) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.export_signature), Modifier.weight(1f))
        Switch(checked = signature != null, onCheckedChange = { onChange(if (it) Signature() else null) })
    }
    if (signature == null) return
    OutlinedTextField(
        signature.text,
        { onChange(signature.copy(text = it)) },
        Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.signature_text)) },
        singleLine = true,
    )
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (p in SignaturePosition.entries) {
            FilterChip(
                selected = signature.position == p,
                onClick = { onChange(signature.copy(position = p)) },
                label = { Text(stringResource(signaturePositionLabel(p))) },
            )
        }
    }
    Text(stringResource(R.string.signature_size), style = MaterialTheme.typography.labelMedium)
    CompactSlider(value = signature.size, onValueChange = { onChange(signature.copy(size = it)) }, valueRange = 0f..0.6f)
    Text(
        stringResource(R.string.signature_opacity, (signature.opacity * 100).roundToInt()),
        style = MaterialTheme.typography.labelMedium,
    )
    CompactSlider(value = signature.opacity, onValueChange = { onChange(signature.copy(opacity = it)) }, valueRange = 0.1f..1f)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NameTemplateEditor(options: ExportOptions, onChange: (ExportOptions) -> Unit) {
    Text(stringResource(R.string.export_name), style = MaterialTheme.typography.labelLarge)
    OutlinedTextField(
        options.nameTemplate,
        { onChange(options.copy(nameTemplate = it.take(100))) },
        Modifier.fillMaxWidth(),
        placeholder = { Text(stringResource(R.string.export_name_placeholder)) },
        singleLine = true,
    )
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (token in ExportTemplates.NAME_TOKENS) {
            SuggestionChip(
                onClick = {
                    val t = options.nameTemplate
                    val joined = if (t.isEmpty() || t.endsWith('_') || t.endsWith('-') || t.endsWith(' ')) t + token else t + "_" + token
                    onChange(options.copy(nameTemplate = joined))
                },
                label = { Text(token) },
            )
        }
    }
    ExportTemplates.fileName(options.nameTemplate, NameFields("IMG_1234.jpg", title = options.iptc.title, width = 2048, height = 1365))
        ?.takeIf { options.nameTemplate.isNotBlank() }
        ?.let {
            Text(
                stringResource(R.string.export_name_preview, "$it.${options.format.extension}"),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    Text(
        stringResource(R.string.export_name_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun sharpenTargetLabel(t: SharpenTarget) = when (t) {
    SharpenTarget.NONE -> R.string.sharpen_none
    SharpenTarget.SCREEN -> R.string.sharpen_screen
    SharpenTarget.MATTE -> R.string.sharpen_matte
    SharpenTarget.GLOSSY -> R.string.sharpen_glossy
}

private fun sharpenAmountLabel(a: SharpenAmount) = when (a) {
    SharpenAmount.LOW -> R.string.sharpen_low
    SharpenAmount.STANDARD -> R.string.sharpen_standard
    SharpenAmount.HIGH -> R.string.sharpen_high
}

private fun signaturePositionLabel(p: SignaturePosition) = when (p) {
    SignaturePosition.BOTTOM_RIGHT -> R.string.signature_bottom_right
    SignaturePosition.BOTTOM_LEFT -> R.string.signature_bottom_left
    SignaturePosition.BOTTOM_CENTER -> R.string.signature_bottom_center
    SignaturePosition.TOP_RIGHT -> R.string.signature_top_right
    SignaturePosition.TOP_LEFT -> R.string.signature_top_left
    SignaturePosition.TILED -> R.string.signature_tiled
}

/**
 * The progress of an export, with the time left once it can be told and a button to stop it.
 * The screen stays on meanwhile: an AI enlargement can take minutes, and the screen turning off
 * could get the app stopped halfway.
 */
@Composable
fun ExportProgressDialog(progress: Float, cancelling: Boolean = false, onCancel: (() -> Unit)? = null) {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    val start = remember { SystemClock.elapsedRealtime() }
    // When it should end, worked out again at each step: between steps the time left counts down.
    var endsAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(progress) {
        val elapsed = SystemClock.elapsedRealtime() - start
        endsAt = if (progress >= 0.02f && elapsed >= 3_000) {
            SystemClock.elapsedRealtime() + (elapsed * (1 - progress) / progress).toLong()
        } else {
            null
        }
    }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = SystemClock.elapsedRealtime()
        }
    }
    AlertDialog(
        onDismissRequest = {},
        title = { Text(stringResource(if (cancelling) R.string.export_cancelling else R.string.exporting)) },
        text = {
            Column {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                val left = endsAt?.let { ((it - now) / 1000).coerceAtLeast(1) }
                Text(
                    when {
                        cancelling || left == null -> " "
                        left < 60 -> stringResource(R.string.export_time_left_seconds, left.toInt())
                        else -> stringResource(R.string.export_time_left_minutes, ((left + 30) / 60).toInt())
                    } + "  " + (progress * 100).roundToInt() + "%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            if (onCancel != null) {
                TextButton(onClick = onCancel, enabled = !cancelling) { Text(stringResource(android.R.string.cancel)) }
            }
        },
    )
}

private fun profileLabel(profile: ColorProfile) = when (profile) {
    ColorProfile.SRGB -> "sRGB"
    ColorProfile.DISPLAY_P3 -> "Display P3"
    ColorProfile.ADOBE_RGB -> "Adobe RGB"
}
