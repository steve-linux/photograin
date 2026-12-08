// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.HdrOn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.render.UltraHdr

/**
 * The HDR switch at the top of the Light panel, as in Lightroom. With it on, the Light sliders
 * reach above SDR white, the range and lift sliders appear under it, and on an HDR screen the
 * photo is shown in HDR once it stops changing ([preview] turns that off to judge the SDR version).
 */
@Composable
internal fun HdrControls(
    on: Boolean,
    onChange: (Boolean) -> Unit,
    preview: Boolean,
    onPreview: (Boolean) -> Unit,
) {
    val view = LocalView.current
    val screen = remember(view) { UltraHdr.screenSupportsHdr(view) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Outlined.HdrOn, contentDescription = null, Modifier.size(20.dp))
            Text(stringResource(R.string.hdr_edit_title), Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Switch(checked = on, onCheckedChange = onChange)
        }
        val hint = when {
            !on -> R.string.hdr_edit_hint_off
            !UltraHdr.supported -> R.string.hdr_edit_hint_old_android
            !screen -> R.string.hdr_edit_hint_sdr_screen
            preview -> R.string.hdr_edit_hint_preview
            else -> R.string.hdr_edit_hint_sdr_preview
        }
        Text(
            stringResource(hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (on && screen) {
            FilterChip(
                selected = preview,
                onClick = { onPreview(!preview) },
                label = { Text(stringResource(R.string.hdr_edit_preview)) },
            )
        }
    }
}
