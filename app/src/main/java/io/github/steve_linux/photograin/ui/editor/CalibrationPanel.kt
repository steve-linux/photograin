// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Calibration
import io.github.steve_linux.photograin.model.Primary
import io.github.steve_linux.photograin.model.PrimaryShift
import kotlin.math.roundToInt

/** Lightroom's Calibration panel: shadow tint, then hue and saturation of each primary. */
@Composable
internal fun CalibrationPanel(calibration: Calibration, onChange: (Calibration) -> Unit, onCommit: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Text(stringResource(R.string.calibration_hint), style = MaterialTheme.typography.bodySmall)
        Section(R.string.param_shadows)
        CalibrationSlider(
            label = stringResource(R.string.param_tint),
            value = calibration.shadowTint,
            gradient = SliderGradients.tint,
            onChange = { onChange(calibration.copy(shadowTint = it)) },
            onCommit = onCommit,
        )
        for (primary in Primary.entries) {
            val shift = calibration[primary]
            fun set(next: PrimaryShift) = onChange(calibration.with(primary, next))
            Section(primaryLabel(primary))
            CalibrationSlider(
                label = stringResource(R.string.hsl_hue),
                value = shift.hue,
                gradient = primaryHueGradient(primary),
                onChange = { set(shift.copy(hue = it)) },
                onCommit = onCommit,
            )
            CalibrationSlider(
                label = stringResource(R.string.hsl_saturation),
                value = shift.saturation,
                gradient = listOf(Color(0xFF8C8C8C), primaryColor(primary, 0f)),
                onChange = { set(shift.copy(saturation = it)) },
                onCommit = onCommit,
            )
        }
        TextButton(
            enabled = !calibration.isNeutral,
            onClick = { onChange(Calibration()); onCommit() },
        ) { Text(stringResource(R.string.calibration_reset)) }
    }
}

@Composable
private fun Section(label: Int) {
    Text(stringResource(label), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun CalibrationSlider(
    label: String,
    value: Float,
    gradient: List<Color>,
    onChange: (Float) -> Unit,
    onCommit: () -> Unit,
) {
    val n = (value * 100).roundToInt()
    ParamSlider(
        label = label,
        value = value,
        range = -1f..1f,
        display = if (n > 0) "+$n" else "$n",
        onChange = onChange,
        onChangeFinished = onCommit,
        onReset = { onChange(0f); onCommit() },
        gradient = gradient,
    )
}

private fun primaryLabel(primary: Primary) = when (primary) {
    Primary.RED -> R.string.calibration_red
    Primary.GREEN -> R.string.calibration_green
    Primary.BLUE -> R.string.calibration_blue
}

private fun primaryColor(primary: Primary, shiftDegrees: Float): Color {
    val hue = primary.ordinal * 120f + shiftDegrees
    return Color.hsv((hue % 360f + 360f) % 360f, 0.8f, 0.9f)
}

/** Left end: the hue the primary turns toward at -100; right end: at +100. */
private fun primaryHueGradient(primary: Primary): List<Color> {
    val max = Calibration.MAX_HUE_DEGREES.toFloat()
    return listOf(primaryColor(primary, -max), primaryColor(primary, 0f), primaryColor(primary, max))
}
