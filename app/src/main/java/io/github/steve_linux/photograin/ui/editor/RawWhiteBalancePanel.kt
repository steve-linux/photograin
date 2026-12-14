// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Colorize
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.RawColor
import io.github.steve_linux.photograin.model.RawWhiteBalance
import io.github.steve_linux.photograin.model.WbPreset
import kotlin.math.roundToInt
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint

/**
 * White balance of a RAW file, as Lightroom shows it: the camera's presets, then the
 * temperature in kelvin and the tint. Moving either slider makes the balance custom.
 */
@Composable
fun RawWhiteBalancePanel(
    color: RawColor,
    wb: RawWhiteBalance,
    picking: Boolean,
    autoEnabled: Boolean,
    onPreset: (WbPreset) -> Unit,
    onPicking: (Boolean) -> Unit,
    onKelvin: (Float) -> Unit,
    onTint: (Float) -> Unit,
    onChangeFinished: () -> Unit,
) {
    val (kelvin, tint) = color.displayed(wb)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (preset in WbPreset.entries) {
                FilterChip(
                    selected = wb.preset == preset,
                    enabled = preset != WbPreset.AUTO || autoEnabled,
                    onClick = { onPreset(preset) },
                    label = { Text(stringResource(presetLabel(preset))) },
                )
            }
            FilterChip(
                selected = picking,
                onClick = { onPicking(!picking) },
                label = { Text(stringResource(R.string.wb_pick_label)) },
                leadingIcon = { Icon(Icons.Outlined.Colorize, stringResource(R.string.wb_pick), Modifier.size(18.dp)) },
            )
        }
        if (picking) {
            Text(
                stringResource(R.string.wb_pick_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ParamSlider(
            label = stringResource(R.string.param_temperature),
            help = R.string.help_wb_raw,
            value = KelvinScale.toPosition(kelvin),
            range = 0f..1f,
            display = "${kelvin.roundToInt()} K",
            onChange = { onKelvin(KelvinScale.fromPosition(it)) },
            onChangeFinished = onChangeFinished,
            onReset = { onPreset(WbPreset.AS_SHOT) },
            gradient = SliderGradients.forParam("temperature"),
        )
        ParamSlider(
            label = stringResource(R.string.param_tint),
            help = R.string.help_param_tint,
            value = tint,
            range = -RawWhiteBalance.MAX_TINT..RawWhiteBalance.MAX_TINT,
            display = tint.roundToInt().let { if (it > 0) "+$it" else "$it" },
            onChange = { onTint(it.roundToInt().toFloat()) },
            onChangeFinished = onChangeFinished,
            onReset = { onPreset(WbPreset.AS_SHOT) },
            gradient = SliderGradients.forParam("tint"),
        )
    }
}

/**
 * Slider positions for temperatures, even in mireds as Lightroom's slider is: the warm end,
 * where a few hundred kelvin matter, gets most of the travel.
 */
internal object KelvinScale {
    private const val MIRED_LOW = 1e6f / RawWhiteBalance.MIN_KELVIN
    private const val MIRED_HIGH = 1e6f / RawWhiteBalance.MAX_KELVIN

    fun toPosition(kelvin: Float) = ((MIRED_LOW - 1e6f / kelvin) / (MIRED_LOW - MIRED_HIGH)).coerceIn(0f, 1f)

    /** The temperature at [position], rounded to 50 K. */
    fun fromPosition(position: Float): Float {
        val k = 1e6f / (MIRED_LOW - position.coerceIn(0f, 1f) * (MIRED_LOW - MIRED_HIGH))
        return ((k / 50f).roundToInt() * 50f).coerceIn(RawWhiteBalance.MIN_KELVIN, RawWhiteBalance.MAX_KELVIN)
    }
}

@StringRes
private fun presetLabel(preset: WbPreset) = when (preset) {
    WbPreset.AS_SHOT -> R.string.wb_as_shot
    WbPreset.AUTO -> R.string.wb_preset_auto
    WbPreset.DAYLIGHT -> R.string.wb_daylight
    WbPreset.CLOUDY -> R.string.wb_cloudy
    WbPreset.SHADE -> R.string.wb_shade
    WbPreset.TUNGSTEN -> R.string.wb_tungsten
    WbPreset.FLUORESCENT -> R.string.wb_fluorescent
    WbPreset.FLASH -> R.string.wb_flash
    WbPreset.CUSTOM -> R.string.wb_custom
}
