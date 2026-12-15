// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.PhotoLibraryQuery.ColorLabel

@StringRes
internal fun colorLabelName(label: ColorLabel): Int = when (label) {
    ColorLabel.NONE -> R.string.photo_label_none
    ColorLabel.RED -> R.string.photo_label_red
    ColorLabel.YELLOW -> R.string.photo_label_yellow
    ColorLabel.GREEN -> R.string.photo_label_green
    ColorLabel.BLUE -> R.string.photo_label_blue
    ColorLabel.PURPLE -> R.string.photo_label_purple
}

internal fun ColorLabel.color(): Color = Color(argb)

/** A round swatch of the label's color, as Lightroom marks labelled photos. */
@Composable
internal fun ColorLabelDot(label: ColorLabel, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(label.color())
            .border(1.dp, MaterialTheme.colorScheme.surface, CircleShape),
    )
}

/** The five colors in a row; tapping the chosen one again clears it, as with flags. */
@Composable
fun ColorLabelPicker(label: ColorLabel, onLabel: (ColorLabel) -> Unit) {
    Text(
        stringResource(R.string.photo_label),
        modifier = Modifier.padding(top = 12.dp),
        style = MaterialTheme.typography.labelLarge,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        for (option in ColorLabel.entries.drop(1)) {
            val chosen = option == label
            val name = stringResource(colorLabelName(option))
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(option.color())
                    .border(
                        if (chosen) 3.dp else 1.dp,
                        if (chosen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape,
                    )
                    .clickable(role = Role.RadioButton) { onLabel(if (chosen) ColorLabel.NONE else option) }
                    .semantics {
                        contentDescription = name
                        selected = chosen
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (chosen) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
            }
        }
    }
}
