// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.model.Advice
import io.github.steve_linux.photograin.model.AdviceKind
import io.github.steve_linux.photograin.model.EditAdvisor
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.PhotoFacts
import java.util.Locale
import kotlin.math.abs

/**
 * The editing assistant: what to do next with this photo, each with its reason and a button
 * that does it. The advice follows the edit, so a piece of advice goes once it is followed.
 */
@Composable
internal fun AssistantPanel(
    facts: PhotoFacts?,
    edit: EditState,
    dismissed: Set<AdviceKind>,
    denoiseAvailable: Boolean,
    busy: Boolean,
    onFollow: (Advice) -> Unit,
    onDismiss: (AdviceKind) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (facts == null) {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.assistant_looking), style = MaterialTheme.typography.bodyMedium)
            }
            return@Column
        }
        val advice = remember(facts, edit, dismissed, denoiseAvailable) {
            EditAdvisor.advise(facts.copy(denoiseAvailable = denoiseAvailable), edit, dismissed)
        }
        if (advice.isEmpty()) {
            Text(
                stringResource(R.string.assistant_nothing),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
            return@Column
        }
        for (item in advice) {
            AdviceRow(item, busy, onFollow = { onFollow(item) }, onDismiss = { onDismiss(item.kind) })
        }
    }
}

@Composable
private fun AdviceRow(advice: Advice, busy: Boolean, onFollow: () -> Unit, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            Icons.Outlined.Lightbulb,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(adviceTitle(advice), style = MaterialTheme.typography.titleSmall)
            Text(
                adviceReason(advice),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(6.dp))
        FilledTonalButton(onClick = onFollow, enabled = !busy) {
            Text(stringResource(R.string.assistant_apply), style = MaterialTheme.typography.labelLarge)
        }
        IconButton(onClick = onDismiss) {
            Icon(Icons.Outlined.Close, stringResource(R.string.assistant_dismiss), modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun adviceTitle(advice: Advice): String = when (advice.kind) {
    AdviceKind.STRAIGHTEN -> stringResource(R.string.advice_straighten, degrees(advice.value))
    AdviceKind.LENS -> stringResource(R.string.advice_lens)
    AdviceKind.HIGHLIGHTS -> stringResource(R.string.advice_highlights)
    AdviceKind.BRIGHTEN -> stringResource(R.string.advice_brighten)
    AdviceKind.DARKEN -> stringResource(R.string.advice_darken)
    AdviceKind.CONTRAST -> stringResource(R.string.advice_contrast)
    AdviceKind.WHITE_BALANCE -> stringResource(R.string.advice_white_balance)
    AdviceKind.VIBRANCE -> stringResource(R.string.advice_vibrance)
    AdviceKind.NOISE_AI -> stringResource(R.string.advice_noise_ai)
    AdviceKind.NOISE -> stringResource(R.string.advice_noise)
    AdviceKind.SKY -> stringResource(R.string.advice_sky)
    AdviceKind.SUBJECT_LIGHT -> stringResource(R.string.advice_subject_light)
    AdviceKind.SUBJECT_POP -> stringResource(R.string.advice_subject_pop)
}

@Composable
private fun adviceReason(advice: Advice): String = when (advice.kind) {
    AdviceKind.STRAIGHTEN -> stringResource(R.string.advice_straighten_why)
    AdviceKind.LENS -> stringResource(R.string.advice_lens_why)
    AdviceKind.HIGHLIGHTS -> stringResource(R.string.advice_highlights_why)
    AdviceKind.BRIGHTEN -> stringResource(R.string.advice_brighten_why)
    AdviceKind.DARKEN -> stringResource(R.string.advice_darken_why)
    AdviceKind.CONTRAST -> stringResource(R.string.advice_contrast_why)
    AdviceKind.WHITE_BALANCE -> stringResource(if (advice.value > 0f) R.string.advice_warm_why else R.string.advice_cool_why)
    AdviceKind.VIBRANCE -> stringResource(R.string.advice_vibrance_why)
    AdviceKind.NOISE_AI, AdviceKind.NOISE -> stringResource(R.string.advice_noise_why, advice.value.toInt())
    AdviceKind.SKY -> stringResource(R.string.advice_sky_why)
    AdviceKind.SUBJECT_LIGHT -> stringResource(R.string.advice_subject_light_why)
    AdviceKind.SUBJECT_POP -> stringResource(R.string.advice_subject_pop_why)
}

private fun degrees(value: Float) = String.format(Locale.getDefault(), "%.1f°", abs(value))
