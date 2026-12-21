// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.LutEntry
import io.github.steve_linux.photograin.model.Profile
import io.github.steve_linux.photograin.model.Profiles
import kotlin.math.roundToInt
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint

/**
 * Lightroom's profile browser in short: basic and creative profiles, the imported tables
 * (.cube, or DNG camera profiles .dcp baked into one), and the amount of the chosen one.
 */
@Composable
fun ProfilePanel(
    profile: Profile,
    luts: List<LutEntry>,
    lutLoaded: Boolean,
    onSelect: (String) -> Unit,
    onSelectLut: (LutEntry) -> Unit,
    onImport: (Uri) -> Unit,
    onDeleteLut: (LutEntry) -> Unit,
    onAmount: (Float) -> Unit,
    onAmountFinished: () -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(onImport)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .panelHeight()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        for ((creative, title) in listOf(false to R.string.profile_basic, true to R.string.profile_creative)) {
            GroupTitle(title)
            ChipRow {
                for (p in Profiles.BUILT_IN.filter { it.creative == creative }) {
                    FilterChip(
                        selected = profile.lutId == null && profile.id == p.id,
                        onClick = { onSelect(p.id) },
                        label = { Text(stringResource(profileLabel(p.id))) },
                    )
                }
            }
        }
        GroupTitle(R.string.profile_imported)
        ChipRow {
            for (entry in luts) {
                InputChip(
                    selected = profile.lutId == entry.id,
                    onClick = { onSelectLut(entry) },
                    label = { Text(entry.name) },
                    trailingIcon = {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = stringResource(R.string.look_delete, entry.name),
                            modifier = Modifier.size(18.dp).clickable { onDeleteLut(entry) },
                        )
                    },
                )
            }
            AssistChip(
                onClick = { picker.launch(arrayOf("*/*")) },
                label = { Text(stringResource(R.string.profile_import)) },
                leadingIcon = { Icon(Icons.Outlined.FileOpen, null, Modifier.size(18.dp)) },
            )
        }
        if (profile.lutId != null && !lutLoaded) {
            Text(
                stringResource(R.string.look_lut_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp),
            )
        }
        if (!profile.isDefault) {
            ParamSlider(
                label = stringResource(R.string.profile_amount),
                help = R.string.help_profile,
                value = profile.amount,
                range = 0f..Profile.MAX_AMOUNT,
                display = "${(profile.amount * 100).roundToInt()}%",
                onChange = onAmount,
                onChangeFinished = onAmountFinished,
                onReset = { onAmount(1f); onAmountFinished() },
            )
        }
    }
}

@Composable
private fun GroupTitle(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp),
    )
}

@Composable
private fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@StringRes
private fun profileLabel(id: String): Int = when (id) {
    "neutral" -> R.string.profile_neutral
    "landscape" -> R.string.profile_landscape
    "portrait" -> R.string.profile_portrait
    "vivid" -> R.string.profile_vivid
    "monochrome" -> R.string.profile_monochrome
    "vintage" -> R.string.profile_vintage
    "cinematic" -> R.string.profile_cinematic
    "warm_film" -> R.string.profile_warm_film
    "cool_modern" -> R.string.profile_cool_modern
    "bw_contrast" -> R.string.profile_bw_contrast
    "sepia" -> R.string.profile_sepia
    else -> R.string.profile_color
}
