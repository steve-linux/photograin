// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.PhotoAssistant
import io.github.steve_linux.photograin.model.ActionTarget
import io.github.steve_linux.photograin.model.AssistantAction
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The assistant's chat: questions about the photo answered by the model of the assistant
 * pack, on the phone. The answer is written as it comes and can be stopped.
 */
@Composable
internal fun AssistantChat(
    messages: List<ChatMessage>,
    installed: Boolean,
    loading: Boolean,
    answering: Boolean,
    failed: Boolean,
    applying: Boolean,
    onAsk: (String) -> Unit,
    onStop: () -> Unit,
    onClear: () -> Unit,
    onApply: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        if (!installed) {
            Text(
                stringResource(if (PhotoAssistant.supported) R.string.assistant_chat_missing else R.string.assistant_chat_unsupported),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp),
            )
            return@Column
        }
        var question by rememberSaveable { mutableStateOf("") }
        fun send(text: String) {
            if (text.isBlank() || answering) return
            onAsk(text)
            question = ""
        }

        if (messages.isEmpty()) {
            Text(
                stringResource(R.string.assistant_chat_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
            )
            val starters = listOf(
                R.string.assistant_q_improve, R.string.assistant_q_light, R.string.assistant_q_style, R.string.assistant_q_shoot,
            ).map { stringResource(it) }
            Row(
                Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (s in starters) SuggestionChip(onClick = { send(s) }, label = { Text(s) })
            }
        } else {
            val list = rememberLazyListState()
            val lastLength = messages.lastOrNull()?.text?.length ?: 0
            LaunchedEffect(messages.size, lastLength) { list.scrollToItem(messages.lastIndex.coerceAtLeast(0), Int.MAX_VALUE / 2) }
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 240.dp),
                state = list,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                itemsIndexed(messages) { index, message ->
                    val last = index == messages.lastIndex
                    if (message.applied != null) {
                        AppliedNote(message.applied, onUndo = onUndo.takeIf { last && message.applied.isNotEmpty() && !answering })
                    } else {
                        Bubble(message, thinking = loading && last && !message.fromUser)
                    }
                    if (last && !message.fromUser && message.applied == null && message.text.isNotBlank()) {
                        if (applying) {
                            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.assistant_applying), style = MaterialTheme.typography.bodySmall)
                            }
                        } else if (!answering) {
                            TextButton(onClick = onApply) {
                                Icon(Icons.Outlined.AutoFixHigh, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.assistant_apply_edits))
                            }
                        }
                    }
                }
            }
        }
        if (failed) {
            Text(
                stringResource(R.string.assistant_chat_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(4.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                placeholder = { Text(stringResource(R.string.assistant_chat_hint)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send(question) }),
                modifier = Modifier.weight(1f),
            )
            if (answering) {
                IconButton(onClick = onStop) { Icon(Icons.Outlined.Stop, stringResource(R.string.assistant_chat_stop)) }
            } else {
                IconButton(onClick = { send(question) }, enabled = question.isNotBlank()) {
                    Icon(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.assistant_chat_send))
                }
                if (messages.isNotEmpty()) {
                    IconButton(onClick = onClear) { Icon(Icons.Outlined.DeleteSweep, stringResource(R.string.assistant_chat_clear)) }
                }
            }
        }
    }
}

/** What the assistant changed on the photo, or that it found nothing to change. */
@Composable
private fun AppliedNote(actions: List<AssistantAction>, onUndo: (() -> Unit)?) {
    val parts = actions.map { actionLabel(it) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (parts.isEmpty()) stringResource(R.string.assistant_applied_none) else stringResource(R.string.assistant_applied, parts.joinToString(" · ")),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (onUndo != null) TextButton(onClick = onUndo) { Text(stringResource(R.string.assistant_undo)) }
    }
}

@Composable
private fun actionLabel(action: AssistantAction): String {
    action.preset?.let { return stringResource(R.string.assistant_preset, stringResource(presetLabel(it))) }
    val param = action.param ?: return ""
    val value = if (param == "exposure") {
        String.format(Locale.getDefault(), "%+.1f EV", action.change)
    } else {
        String.format(Locale.getDefault(), "%+d", (action.change * 100).roundToInt())
    }
    val slider = stringResource(paramLabel(param)) + " " + value
    val target = when (action.target) {
        ActionTarget.SKY -> R.string.assistant_target_sky
        ActionTarget.SUBJECT -> R.string.assistant_target_subject
        ActionTarget.BACKGROUND -> R.string.assistant_target_background
        null -> return slider
    }
    return stringResource(target) + ": " + slider
}

@Composable
private fun Bubble(message: ChatMessage, thinking: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = if (message.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        Row(
            Modifier.widthIn(max = 520.dp)
                .background(if (message.fromUser) colors.primaryContainer else colors.surfaceContainerHigh, RoundedCornerShape(12.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (thinking && message.text.isEmpty()) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.assistant_chat_looking), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            } else {
                Text(
                    message.text.ifEmpty { "…" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (message.fromUser) colors.onPrimaryContainer else colors.onSurface,
                )
            }
        }
    }
}
