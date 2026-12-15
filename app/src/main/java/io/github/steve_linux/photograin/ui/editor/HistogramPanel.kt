// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.render.RgbHistogram

@Composable
internal fun HistogramPanel(
    histogram: RgbHistogram?,
    autoLightEnabled: Boolean,
    onAutoLight: () -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    showClipping: Boolean,
    onClippingChange: (Boolean) -> Unit,
    showVectorscope: Boolean = false,
    onVectorscopeChange: ((Boolean) -> Unit)? = null,
    /** False when Auto and the histogram switch sit in the panel bar instead (see LightPanelActions). */
    chips: Boolean = true,
) {
    if (!chips && !expanded) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (chips) SuggestionChip(
                onClick = onAutoLight,
                enabled = autoLightEnabled,
                label = { Text(stringResource(R.string.auto_light)) },
                icon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
            )
            if (chips) FilterChip(
                selected = expanded,
                onClick = { onExpandedChange(!expanded) },
                label = { Text(stringResource(R.string.histogram_rgb)) },
            )
            if (expanded) {
                FilterChip(
                    selected = showClipping,
                    onClick = { onClippingChange(!showClipping) },
                    label = { Text(stringResource(R.string.histogram_clipping)) },
                )
                if (onVectorscopeChange != null) FilterChip(
                    selected = showVectorscope,
                    onClick = { onVectorscopeChange(!showVectorscope) },
                    label = { Text(stringResource(R.string.vectorscope)) },
                )
            }
        }
        if (expanded) {
            if (showVectorscope) {
                // Side by side, as tall as the scope needs to be legible.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HistogramGraph(
                        histogram,
                        Modifier.weight(1f).height(SCOPE_SIZE),
                        showClipping = showClipping,
                        onClippingChange = onClippingChange,
                        corner = 8.dp,
                    )
                    VectorscopeGraph(histogram?.vectorscope, Modifier.size(SCOPE_SIZE), corner = 8.dp)
                }
            } else {
                HistogramGraph(
                    histogram,
                    Modifier.fillMaxWidth().height(72.dp),
                    showClipping = showClipping,
                    onClippingChange = onClippingChange,
                    corner = 8.dp,
                )
            }
            if (showClipping) {
                Text(
                    stringResource(R.string.histogram_clipping_legend),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Auto light and the histogram switch, small enough for the panel bar. */
@Composable
internal fun LightPanelActions(
    autoLightEnabled: Boolean,
    onAutoLight: () -> Unit,
    histogramOpen: Boolean,
    onHistogramOpen: (Boolean) -> Unit,
) {
    val autoLabel = stringResource(R.string.auto_light)
    TextButton(
        onClick = onAutoLight,
        enabled = autoLightEnabled,
        contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.height(32.dp).semantics { contentDescription = autoLabel },
    ) {
        Icon(Icons.Outlined.AutoAwesome, contentDescription = null, Modifier.size(16.dp))
        Text(stringResource(R.string.auto_short), Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelLarge)
    }
    IconToggleButton(checked = histogramOpen, onCheckedChange = onHistogramOpen, modifier = Modifier.size(36.dp)) {
        Icon(Icons.Outlined.BarChart, stringResource(R.string.histogram_rgb), Modifier.size(20.dp))
    }
}

/** Side of the vectorscope in the Light panel. */
private val SCOPE_SIZE = 104.dp
