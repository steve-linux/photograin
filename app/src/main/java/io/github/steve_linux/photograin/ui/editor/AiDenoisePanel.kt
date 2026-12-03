// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import kotlin.math.roundToInt

/**
 * Above the Noise sliders: how to get the AI noise reduction when its model pack is missing,
 * and how far the model is while it works on the photo ([progress], 0..1).
 */
@Composable
fun AiDenoiseStatus(available: Boolean, progress: Float?) {
    if (available && progress == null) return
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        if (!available) {
            Text(
                stringResource(R.string.ai_denoise_missing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (progress != null) {
            Text(
                stringResource(R.string.ai_denoise_working, (progress * 100).roundToInt()),
                style = MaterialTheme.typography.bodySmall,
            )
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
        }
    }
}
