// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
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
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SuggestionChip(
                onClick = onAutoLight,
                enabled = autoLightEnabled,
                label = { Text(stringResource(R.string.auto_light)) },
                icon = { Icon(Icons.Outlined.AutoAwesome, contentDescription = null) },
            )
            FilterChip(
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
            }
        }
        if (expanded) {
            HistogramGraph(
                histogram,
                Modifier.fillMaxWidth().height(72.dp),
                showClipping = showClipping,
                onClippingChange = onClippingChange,
                corner = 8.dp,
            )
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
