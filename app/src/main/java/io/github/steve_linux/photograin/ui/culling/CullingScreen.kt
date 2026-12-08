// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.culling

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.CatalogStore
import io.github.steve_linux.photograin.data.CullingAnalyzer
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.SceneSegmenter
import io.github.steve_linux.photograin.model.CullGroup
import io.github.steve_linux.photograin.model.CullReason
import io.github.steve_linux.photograin.model.CullVerdict
import io.github.steve_linux.photograin.model.Culling
import io.github.steve_linux.photograin.model.DevicePhoto
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.Shot
import io.github.steve_linux.photograin.ui.home.DeviceThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Which groups the screen lists. */
private enum class GroupFilter { ALL, DUPLICATES, SIMILAR }

/**
 * Assisted culling: measures [photos], groups those that look alike (bursts, retakes, copies)
 * and suggests the one to keep in each, by focus, open eyes and exposure. A tap on a photo
 * keeps it or lets it go; the choice then becomes Pick and Reject flags, and the photos let go
 * can be moved to the system's trash. All on the phone.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CullingScreen(photos: List<DevicePhoto>, onOpen: (Uri) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uris = remember(photos) { photos.map { Uri.parse(it.uri) } }
    LaunchedEffect(uris) { CullingAnalyzer.analyze(context, uris) }
    // Measuring hundreds of photos costs battery: it stops with the screen and resumes next time.
    DisposableEffect(Unit) { onDispose { CullingAnalyzer.cancel() } }
    val progress by CullingAnalyzer.progress.collectAsStateWithLifecycle()
    val analyses by CullingAnalyzer.analyses.collectAsStateWithLifecycle()
    var strictness by rememberSaveable { mutableStateOf(Culling.Strictness.NORMAL) }
    var filter by rememberSaveable { mutableStateOf(GroupFilter.ALL) }
    // Photos moved to the trash while the screen is open.
    var gone by remember { mutableStateOf(emptySet<String>()) }
    val groups by produceState<List<CullGroup>?>(null, analyses, strictness, gone, photos) {
        value = withContext(Dispatchers.Default) {
            val shots = photos.filter { it.uri !in gone }.mapNotNull { p ->
                analyses[CatalogStore.keyOf(Uri.parse(p.uri))]?.let { Shot(p.uri, p.takenMillis, it) }
            }
            Culling.groups(shots, strictness)
        }
    }
    // The person's own choices, over the suggestion; by photo.
    val kept = remember { mutableStateMapOf<String, Boolean>() }
    fun isKept(v: CullVerdict) = kept[v.shot.uri] ?: v.best
    val shown = groups.orEmpty().filter {
        when (filter) {
            GroupFilter.ALL -> true
            GroupFilter.DUPLICATES -> it.duplicates
            GroupFilter.SIMILAR -> !it.duplicates
        }
    }
    val letGo = shown.flatMap { g -> g.verdicts.filter { !isKept(it) }.map { it.shot.uri } }
    val keepers = shown.sumOf { g -> g.verdicts.count(::isKept) }
    val facesAvailable = remember { SceneSegmenter.isInstalled(context) }
    var confirmTrash by remember { mutableStateOf(false) }
    var pendingTrash by remember { mutableStateOf(emptyList<String>()) }
    val trash = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val moved = pendingTrash
            gone = gone + moved
            CullingAnalyzer.forget(context, moved.map(Uri::parse))
            Toast.makeText(
                context,
                context.resources.getQuantityString(R.plurals.culling_trashed, moved.size, moved.size),
                Toast.LENGTH_SHORT,
            ).show()
        }
        pendingTrash = emptyList()
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.close)) }
                    Text(stringResource(R.string.culling_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                }
                val p = progress
                if (p != null) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                stringResource(R.string.culling_analyzing, p.done, p.total),
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { CullingAnalyzer.cancel() }) { Text(stringResource(R.string.look_cancel)) }
                        }
                        LinearProgressIndicator(
                            progress = { if (p.total == 0) 0f else p.done / p.total.toFloat() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                if (!facesAvailable) {
                    Text(
                        stringResource(R.string.culling_needs_masks),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (f in GroupFilter.entries) {
                        FilterChip(
                            selected = filter == f,
                            onClick = { filter = f },
                            label = {
                                Text(
                                    stringResource(
                                        when (f) {
                                            GroupFilter.ALL -> R.string.culling_filter_all
                                            GroupFilter.DUPLICATES -> R.string.culling_filter_duplicates
                                            GroupFilter.SIMILAR -> R.string.culling_filter_similar
                                        },
                                    ),
                                )
                            },
                        )
                    }
                    Box(Modifier.width(8.dp))
                    for (s in Culling.Strictness.entries) {
                        FilterChip(
                            selected = strictness == s,
                            onClick = { strictness = s },
                            label = {
                                Text(
                                    stringResource(
                                        when (s) {
                                            Culling.Strictness.STRICT -> R.string.culling_strict
                                            Culling.Strictness.NORMAL -> R.string.culling_normal
                                            Culling.Strictness.LOOSE -> R.string.culling_loose
                                        },
                                    ),
                                )
                            },
                        )
                    }
                }
                val list = groups
                when {
                    list == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
                    shown.isEmpty() -> Text(
                        stringResource(if (p != null) R.string.culling_waiting else R.string.culling_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                    else -> {
                        Text(
                            pluralStringResource(R.plurals.culling_summary, shown.size, shown.size, keepers, letGo.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        LazyColumn(
                            Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(shown, key = { it.verdicts.first().shot.uri }) { group ->
                                GroupCard(
                                    group = group,
                                    isKept = ::isKept,
                                    onToggle = { v -> kept[v.shot.uri] = !isKept(v) },
                                    onOpen = { v -> onOpen(Uri.parse(v.shot.uri)) },
                                )
                            }
                        }
                        Surface(color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (Build.VERSION.SDK_INT >= 30) {
                                    OutlinedButton(onClick = { confirmTrash = true }, enabled = letGo.isNotEmpty()) {
                                        Icon(Icons.Outlined.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Text(stringResource(R.string.culling_trash), modifier = Modifier.padding(start = 6.dp))
                                    }
                                }
                                Box(Modifier.weight(1f))
                                Button(onClick = {
                                    val prefs = Preferences(context)
                                    var picks = 0
                                    var rejects = 0
                                    for (g in shown) for (v in g.verdicts) {
                                        val keep = isKept(v)
                                        prefs.setFlag(Uri.parse(v.shot.uri), if (keep) PhotoLibraryQuery.Flag.PICK else PhotoLibraryQuery.Flag.REJECT)
                                        if (keep) picks++ else rejects++
                                    }
                                    Toast.makeText(context, context.getString(R.string.culling_flagged, picks, rejects), Toast.LENGTH_SHORT).show()
                                }) { Text(stringResource(R.string.culling_flag)) }
                            }
                        }
                    }
                }
            }
        }
        if (confirmTrash) {
            AlertDialog(
                onDismissRequest = { confirmTrash = false },
                title = { Text(stringResource(R.string.culling_trash)) },
                text = { Text(pluralStringResource(R.plurals.culling_trash_confirm, letGo.size, letGo.size)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmTrash = false
                        if (Build.VERSION.SDK_INT >= 30 && letGo.isNotEmpty()) {
                            // The system asks once more and keeps the photos in its trash for 30 days.
                            runCatching {
                                val request = MediaStore.createTrashRequest(context.contentResolver, letGo.map(Uri::parse), true)
                                pendingTrash = letGo
                                trash.launch(IntentSenderRequest.Builder(request.intentSender).build())
                            }.onFailure {
                                pendingTrash = emptyList()
                                Toast.makeText(context, R.string.culling_trash_failed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }) { Text(stringResource(R.string.culling_trash_go)) }
                },
                dismissButton = { TextButton(onClick = { confirmTrash = false }) { Text(stringResource(R.string.look_cancel)) } },
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GroupCard(
    group: CullGroup,
    isKept: (CullVerdict) -> Boolean,
    onToggle: (CullVerdict) -> Unit,
    onOpen: (CullVerdict) -> Unit,
) {
    val time = remember(group) {
        Instant.ofEpochMilli(group.startMillis).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))
    }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(
                pluralStringResource(
                    if (group.duplicates) R.plurals.culling_group_duplicates else R.plurals.culling_group_similar,
                    group.verdicts.size,
                    group.verdicts.size,
                    time,
                ),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(group.verdicts, key = { it.shot.uri }) { v ->
                    val keep = isKept(v)
                    Column(Modifier.width(124.dp)) {
                        Box(
                            Modifier
                                .then(
                                    if (keep) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                                    else Modifier,
                                )
                                .padding(3.dp),
                        ) {
                            DeviceThumbnail(
                                uri = Uri.parse(v.shot.uri),
                                selected = keep,
                                description = stringResource(if (keep) R.string.culling_kept else R.string.culling_let_go),
                                modifier = Modifier.combinedClickable(
                                    role = Role.Checkbox,
                                    onClick = { onToggle(v) },
                                    onLongClick = { onOpen(v) },
                                ),
                            )
                            if (v.best) {
                                Row(
                                    Modifier.align(Alignment.BottomStart).padding(4.dp)
                                        .background(MaterialTheme.colorScheme.tertiaryContainer, CircleShape)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        Icons.Filled.Star,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        stringResource(R.string.culling_best),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(start = 2.dp),
                                    )
                                }
                            }
                        }
                        val reasons = v.reasons.map { reasonText(it) }
                        Text(
                            if (reasons.isEmpty()) " " else reasons.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (v.best) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp, start = 2.dp, end = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun reasonText(reason: CullReason): String = stringResource(
    when (reason) {
        CullReason.SHARPEST -> R.string.culling_reason_sharpest
        CullReason.EYES_OPEN -> R.string.culling_reason_eyes_open
        CullReason.EYES_CLOSED -> R.string.culling_reason_eyes_closed
        CullReason.BLURRY -> R.string.culling_reason_blurry
        CullReason.BADLY_EXPOSED -> R.string.culling_reason_exposure
        CullReason.DUPLICATE -> R.string.culling_reason_duplicate
    },
)
