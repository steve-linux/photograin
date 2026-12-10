// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R

/**
 * The name of the open editing panel, with a button that resets just that panel: enabled only
 * when the panel holds a change, the same thing its dot in the Edit bar says.
 */
@Composable
internal fun PanelHeader(@StringRes title: Int, edited: Boolean, onReset: () -> Unit) {
    val name = stringResource(title)
    Row(
        Modifier.fillMaxWidth().height(40.dp).padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        IconButton(onClick = onReset, enabled = edited) {
            Icon(Icons.Outlined.RestartAlt, stringResource(R.string.reset_panel, name), Modifier.size(20.dp))
        }
    }
}

/**
 * One slim row over the open panel, in place of PanelHeader and the chips under it: the name,
 * the panel's own [actions], its reset button and, when [open] is given, an arrow that folds the
 * panel away so the photo takes the room, as Lightroom does.
 */
@Composable
internal fun PanelBar(
    @StringRes title: Int,
    edited: Boolean,
    onReset: () -> Unit,
    open: Boolean? = null,
    onOpenChange: (Boolean) -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    val name = stringResource(title)
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
        Row(
            Modifier.fillMaxWidth().height(36.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, modifier = Modifier.weight(1f))
            actions()
            IconButton(onClick = onReset, enabled = edited, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Outlined.RestartAlt, stringResource(R.string.reset_panel, name), Modifier.size(20.dp))
            }
            if (open != null) {
                IconButton(onClick = { onOpenChange(!open) }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        if (open) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess,
                        stringResource(if (open) R.string.panel_hide else R.string.panel_show),
                        Modifier.size(22.dp),
                    )
                }
            }
        }
    }
}

enum class ResetChoice { ADJUSTMENTS, ALL, TO_OPEN }

/** Lightroom's reset choices: adjustments only, everything, or back to the photo as opened. */
@Composable
internal fun ResetDialog(canResetToOpen: Boolean, onDismiss: () -> Unit, onChoose: (ResetChoice) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.reset_title)) },
        text = {
            Column {
                ResetItem(R.string.reset_adjustments, R.string.reset_adjustments_summary, true) { onChoose(ResetChoice.ADJUSTMENTS) }
                ResetItem(R.string.reset_all, R.string.reset_all_summary, true) { onChoose(ResetChoice.ALL) }
                ResetItem(R.string.reset_to_open, R.string.reset_to_open_summary, canResetToOpen) { onChoose(ResetChoice.TO_OPEN) }
                Text(
                    stringResource(R.string.reset_undo_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.look_cancel)) }
        },
    )
}

@Composable
private fun ResetItem(@StringRes title: Int, @StringRes summary: Int, enabled: Boolean, onClick: () -> Unit) {
    val alpha = if (enabled) 1f else 0.38f
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(summary)) },
        colors = ListItemDefaults.colors(
            containerColor = Color.Transparent,
            headlineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
            supportingColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alpha),
        ),
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick),
    )
}
