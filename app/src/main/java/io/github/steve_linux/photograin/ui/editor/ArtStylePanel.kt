// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Adjustments
import io.github.steve_linux.photograin.model.ArtStyle
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint
import kotlin.math.roundToInt

/**
 * The artistic styles of the whole photo: the filters without a model, always there, and the
 * cartoons and paintings of the styles pack, with the style's strength and, for the filters, their
 * two sliders.
 */
@Composable
fun ArtStylePanel(
    adjustments: Adjustments,
    stylesPack: Boolean,
    facesPack: Boolean,
    /** How far the style of the preview is (0..1), or null when it is not being worked out. */
    progress: Float?,
    onSelect: (ArtStyle?) -> Unit,
    /** The picture chosen for the style copied from a picture. */
    onImage: (Uri) -> Unit,
    onAmount: (Float) -> Unit,
    onOptions: (first: Float?, second: Float?) -> Unit,
    onChangeFinished: () -> Unit,
    /** Opens the settings, where the model packs are imported. */
    onOpenModels: () -> Unit = {},
) {
    val selected = ArtStyle.byId(adjustments.artStyle)
    val hasPicture = ArtStyle.decodeCode(adjustments.artStyleCode) != null
    // The system photo picker: no permission needed.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) onImage(uri)
    }
    fun pickPicture() = pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    Column(
        Modifier
            .fillMaxWidth()
            .panelHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        // What a pack would add, first, where it is seen: with a way to the settings that import it.
        if (!stylesPack) {
            PackNotice(R.string.art_style_pack_missing, error = true, onOpenModels)
        } else if (selected?.kind == ArtStyle.Kind.CARTOON && !facesPack) {
            PackNotice(R.string.art_style_faces_hint, error = false, onOpenModels)
        }
        if (progress != null) {
            Text(
                if (progress > 0f && progress < 1f) {
                    stringResource(R.string.art_style_working, (progress * 100).roundToInt())
                } else {
                    stringResource(R.string.art_style_working_short)
                },
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            // Most styles are one run of their model: no steps to count, only that it is working.
            if (progress > 0f) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            } else {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp))
            }
        }
        if (selected != null && (!selected.needsPack || stylesPack)) {
            ParamSlider(
                label = stringResource(R.string.art_style_amount),
                value = adjustments.artStyleAmount,
                range = 0f..1f,
                display = "${(adjustments.artStyleAmount * 100).roundToInt()}%",
                onChange = onAmount,
                onChangeFinished = onChangeFinished,
                onReset = { onAmount(1f); onChangeFinished() },
            )
            if (selected.hasOptions) {
                val (first, second) = optionLabels(selected)
                ParamSlider(
                    label = stringResource(first),
                    value = adjustments.artStyleA,
                    range = 0f..1f,
                    display = "${(adjustments.artStyleA * 100).roundToInt()}",
                    onChange = { onOptions(it, null) },
                    onChangeFinished = onChangeFinished,
                    onReset = { onOptions(selected.defaultA, null); onChangeFinished() },
                )
                ParamSlider(
                    label = stringResource(second),
                    value = adjustments.artStyleB,
                    range = 0f..1f,
                    display = optionBDisplay(selected, adjustments.artStyleB),
                    onChange = { onOptions(null, it) },
                    onChangeFinished = onChangeFinished,
                    onReset = { onOptions(null, selected.defaultB); onChangeFinished() },
                )
            }
        }
        Title(R.string.art_style_classic)
        StyleRow {
            FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.look_none)) })
            for (style in ArtStyle.entries.filter { it.kind == ArtStyle.Kind.FILTER }) StyleChip(style, selected, enabled = true, onSelect)
        }
        Title(R.string.art_style_cartoon)
        StyleRow {
            for (style in ArtStyle.entries.filter { it.kind == ArtStyle.Kind.CARTOON }) StyleChip(style, selected, stylesPack, onSelect)
        }
        Title(R.string.art_style_painting)
        StyleRow {
            for (style in ArtStyle.entries.filter { it.kind == ArtStyle.Kind.PAINTING }) StyleChip(style, selected, stylesPack, onSelect)
        }
        Title(R.string.art_style_from_image_title)
        StyleRow {
            FilterChip(
                selected = selected == ArtStyle.FROM_IMAGE,
                enabled = stylesPack,
                onClick = { if (hasPicture) onSelect(ArtStyle.FROM_IMAGE) else pickPicture() },
                label = { Text(stringResource(R.string.art_style_from_image)) },
            )
            if (selected == ArtStyle.FROM_IMAGE || hasPicture) {
                OutlinedButton(onClick = { pickPicture() }, enabled = stylesPack) {
                    Text(stringResource(if (hasPicture) R.string.art_style_change_image else R.string.art_style_pick_image))
                }
            }
        }
        if (selected == ArtStyle.FROM_IMAGE && stylesPack) {
            Hint(if (hasPicture) R.string.art_style_from_image_hint else R.string.art_style_from_image_missing)
        }
        if (selected != null) Hint(R.string.art_style_hint)
    }
}

@Composable
private fun PackNotice(@StringRes text: Int, error: Boolean, onOpenModels: () -> Unit) {
    Surface(
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 2.dp)) {
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodyMedium,
                color = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
            )
            TextButton(onClick = onOpenModels, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.art_style_open_models))
            }
        }
    }
}

@Composable
private fun StyleChip(style: ArtStyle, selected: ArtStyle?, enabled: Boolean, onSelect: (ArtStyle?) -> Unit) {
    FilterChip(
        selected = style == selected,
        enabled = enabled,
        onClick = { onSelect(style) },
        label = { Text(stringResource(styleLabel(style))) },
    )
}

@Composable
private fun Title(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun Hint(@StringRes text: Int, error: Boolean = false) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun StyleRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

/** The names of the two sliders of a filter style. */
private fun optionLabels(style: ArtStyle): Pair<Int, Int> = when (style) {
    ArtStyle.PIXEL_ART -> R.string.art_style_pixel_size to R.string.art_style_comic_colors
    ArtStyle.WATERCOLOR -> R.string.art_style_brush to R.string.art_style_paper
    ArtStyle.OIL -> R.string.art_style_brush to R.string.art_style_relief
    else -> R.string.art_style_comic_lines to R.string.art_style_comic_colors
}

/** The second slider as the filter reads it: a number of colours where it is one, else 0..100. */
private fun optionBDisplay(style: ArtStyle, value: Float): String = when (style) {
    ArtStyle.COMIC -> "${3 + (value * 9).roundToInt()}"
    ArtStyle.POP_ART -> "${2 + (value * 4).roundToInt()}"
    ArtStyle.PIXEL_ART -> "${2 + (value * 6).roundToInt()}"
    else -> "${(value * 100).roundToInt()}"
}

@StringRes
internal fun styleLabel(style: ArtStyle): Int = when (style) {
    ArtStyle.COMIC -> R.string.art_style_comic
    ArtStyle.POP_ART -> R.string.art_style_popart
    ArtStyle.PIXEL_ART -> R.string.art_style_pixel
    ArtStyle.WATERCOLOR -> R.string.art_style_watercolor
    ArtStyle.OIL -> R.string.art_style_oil
    ArtStyle.ANIME -> R.string.art_style_anime
    ArtStyle.CARTOON_3D -> R.string.art_style_3d
    ArtStyle.HAND_DRAWN -> R.string.art_style_handdrawn
    ArtStyle.SKETCH -> R.string.art_style_sketch
    ArtStyle.ART -> R.string.art_style_art
    ArtStyle.CANDY -> R.string.art_style_candy
    ArtStyle.MOSAIC -> R.string.art_style_mosaic
    ArtStyle.POINTILLISM -> R.string.art_style_pointillism
    ArtStyle.RAIN -> R.string.art_style_rain
    ArtStyle.UDNIE -> R.string.art_style_udnie
    ArtStyle.FROM_IMAGE -> R.string.art_style_from_image
}
