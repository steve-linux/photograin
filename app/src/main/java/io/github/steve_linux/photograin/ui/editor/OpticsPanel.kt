// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Defringe
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.LensCorrection
import kotlin.math.roundToInt

/**
 * Optics, as in Lightroom: chromatic aberration removal, the lens profile when the photo's
 * metadata names a known lens, manual distortion and vignetting for any photo, and manual
 * purple and green fringe removal (Defringe) with its eyedropper.
 */
@Composable
internal fun OpticsPanel(
    profile: LensCorrection?,
    edit: EditState,
    onLensCorrection: (Boolean) -> Unit,
    onRemoveChromaticAberration: (Boolean) -> Unit,
    onDistortion: (Float) -> Unit,
    onVignetting: (Float) -> Unit,
    onDefringe: (Defringe) -> Unit,
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
    onChangeFinished: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 280.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        OpticsSwitch(
            label = stringResource(R.string.optics_remove_ca),
            checked = edit.removeChromaticAberration,
            enabled = true,
            onCheckedChange = onRemoveChromaticAberration,
        )
        OpticsSwitch(
            label = stringResource(R.string.optics_correct_lens),
            checked = edit.correctLens && profile != null,
            enabled = profile != null,
            onCheckedChange = onLensCorrection,
        )
        Text(
            profile?.name ?: stringResource(R.string.optics_no_profile),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OpticsSlider(R.string.optics_distortion, R.string.help_optics_distortion, edit.lensDistortion, onDistortion, onChangeFinished)
        OpticsSlider(R.string.optics_vignetting, R.string.help_optics_vignetting, edit.lensVignetting, onVignetting, onChangeFinished)
        DefringeSection(edit.defringe, onDefringe, picking, onPicking, onChangeFinished)
    }
}

/** Lightroom's Defringe: an amount and a hue range for purple fringes, and the same for green. */
@Composable
private fun DefringeSection(
    defringe: Defringe,
    onDefringe: (Defringe) -> Unit,
    picking: Boolean,
    onPicking: (Boolean) -> Unit,
    onChangeFinished: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.defringe_title), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        FilterChip(
            selected = picking,
            onClick = { onPicking(!picking) },
            label = { Text(stringResource(R.string.wb_pick_label)) },
            leadingIcon = {
                Icon(Icons.Outlined.Colorize, stringResource(R.string.defringe_pick), Modifier.size(18.dp))
            },
        )
    }
    if (picking) {
        Text(
            stringResource(R.string.defringe_pick_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AmountSlider(R.string.defringe_purple_amount, R.string.help_defringe_purple_amount, defringe.purpleAmount, {
        onDefringe(defringe.copy(purpleAmount = it))
    }, onChangeFinished)
    HueRangeSlider(
        label = stringResource(R.string.defringe_purple_hue),
        low = defringe.purpleHueLow,
        high = defringe.purpleHueHigh,
        hues = Defringe.PURPLE_HUES,
        onChange = { low, high -> onDefringe(defringe.copy(purpleHueLow = low, purpleHueHigh = high)) },
        onChangeFinished = onChangeFinished,
    )
    AmountSlider(R.string.defringe_green_amount, R.string.help_defringe_green_amount, defringe.greenAmount, {
        onDefringe(defringe.copy(greenAmount = it))
    }, onChangeFinished)
    HueRangeSlider(
        label = stringResource(R.string.defringe_green_hue),
        low = defringe.greenHueLow,
        high = defringe.greenHueHigh,
        hues = Defringe.GREEN_HUES,
        onChange = { low, high -> onDefringe(defringe.copy(greenHueLow = low, greenHueHigh = high)) },
        onChangeFinished = onChangeFinished,
    )
}

@Composable
private fun AmountSlider(label: Int, help: Int, value: Float, onChange: (Float) -> Unit, onChangeFinished: () -> Unit) {
    ParamSlider(
        label = stringResource(label),
        value = value,
        range = 0f..1f,
        display = "${(value * 100).roundToInt()}",
        onChange = onChange,
        onChangeFinished = onChangeFinished,
        onReset = { onChange(0f); onChangeFinished() },
        help = help,
    )
}

/** A hue range over [hues] (degrees), with the colors it spans painted above the track. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HueRangeSlider(
    label: String,
    low: Float,
    high: Float,
    hues: ClosedFloatingPointRange<Float>,
    onChange: (Float, Float) -> Unit,
    onChangeFinished: () -> Unit,
) {
    val colors = (0..6).map { Color.hsv(hues.start + (hues.endInclusive - hues.start) * it / 6f, 0.75f, 0.9f) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${low.roundToInt()}°–${high.roundToInt()}°",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 10.dp, top = 6.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Brush.horizontalGradient(colors)),
        )
        RangeSlider(
            value = low..high,
            onValueChange = { onChange(it.start, it.endInclusive) },
            onValueChangeFinished = onChangeFinished,
            valueRange = hues,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun OpticsSwitch(label: String, checked: Boolean, enabled: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics { contentDescription = label },
        )
    }
}

@Composable
private fun OpticsSlider(label: Int, help: Int, value: Float, onChange: (Float) -> Unit, onChangeFinished: () -> Unit) {
    val shown = (value * 100).roundToInt()
    ParamSlider(
        label = stringResource(label),
        value = value,
        range = -1f..1f,
        display = if (shown > 0) "+$shown" else "$shown",
        onChange = onChange,
        onChangeFinished = onChangeFinished,
        onReset = { onChange(0f); onChangeFinished() },
        help = help,
    )
}
