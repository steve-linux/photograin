// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.people

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.DevicePhotos
import io.github.steve_linux.photograin.data.FaceIndexer
import io.github.steve_linux.photograin.data.FaceStore
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.model.FaceEntry
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.model.PersonSummary
import io.github.steve_linux.photograin.ui.home.DeviceThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The People view, as Lightroom's: the photos grouped by the faces in them, found on the phone
 * and offline. Off until the user turns it on here or in Settings; it then needs the faces pack.
 */
@Composable
internal fun PeopleTab(modifier: Modifier, recents: List<Uri>, onOpen: (Uri) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val store = remember { FaceStore.get(context) }
    val enabled by store.enabled.collectAsStateWithLifecycle()
    val installed by ModelPacks.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ModelPacks.installed(context) } }
    when {
        !enabled -> PeopleIntro(modifier, onEnable = { store.setEnabled(true) })
        installed == null -> LinearProgressIndicator(modifier.fillMaxWidth())
        installed?.contains(ModelPack.FACES.id) != true -> PackNeeded(modifier, onSettings)
        else -> People(modifier, recents, onOpen)
    }
}

/** What the People view does with faces, and the button that turns it on. */
@Composable
private fun PeopleIntro(modifier: Modifier, onEnable: () -> Unit) {
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Face, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.people_intro_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.people_intro_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(R.string.people_privacy),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onEnable) { Text(stringResource(R.string.people_enable)) }
    }
}

@Composable
private fun PackNeeded(modifier: Modifier, onSettings: () -> Unit) {
    Column(
        modifier.padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.Face, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.people_needs_pack),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onSettings) { Text(stringResource(R.string.people_open_settings)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun People(modifier: Modifier, recents: List<Uri>, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val store = remember { FaceStore.get(context) }
    val index by store.state.collectAsStateWithLifecycle()
    val analyzing by FaceIndexer.progress.collectAsStateWithLifecycle()
    // The photos to look at: the phone's when the Gallery may read them, and the edited ones.
    val access = remember { DevicePhotos.access(context) }
    val sources by produceState<List<Uri>?>(null, recents, access) {
        value = withContext(Dispatchers.IO) {
            (DevicePhotos.query(context).map { Uri.parse(it.uri) } + recents).distinct()
        }
    }
    LaunchedEffect(sources) {
        val all = sources ?: return@LaunchedEffect
        // Photos deleted from the phone take their faces with them; those that only cannot be seen
        // now (a list that fails to load, a memory card taken out) keep them and their names.
        withContext(Dispatchers.IO) {
            val present = DevicePhotos.allUris(context)
            if (present != null && !store.isCardOut(context)) {
                val keys = (present + all.map(Uri::toString)).mapTo(HashSet()) { RecipeStore.keyOf(it) }
                store.update { it.forgetPhotos(it.scanned - keys) }
            }
        }
        FaceIndexer.analyze(context, all)
    }
    var open by rememberSaveable { mutableStateOf<Long?>(null) }
    val person = open?.let { id -> index.people[id] }
    if (person != null) {
        BackHandler { open = null }
        PersonPage(modifier, person.id, onBack = { open = null }, onOpen = onOpen)
        return
    }
    var showAll by rememberSaveable { mutableStateOf(false) }
    val everyone = remember(index) { index.summaries() }
    val listed = if (showAll) everyone else everyone.filter { it.person.name != null || it.photos.size >= 2 }
    val selection = remember { mutableStateListOf<Long>() }
    var merging by remember { mutableStateOf(false) }

    Column(modifier) {
        if (selection.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pluralStringResource(R.plurals.people_selected, selection.size, selection.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { selection.clear() }) { Icon(Icons.Outlined.Close, stringResource(R.string.look_cancel)) }
                    Button(enabled = selection.size >= 2, onClick = { merging = true }) { Text(stringResource(R.string.people_merge)) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val progress = analyzing
            if (progress != null) {
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(stringResource(R.string.people_analyzing, progress.done, progress.total), style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(
                        progress = { if (progress.total == 0) 0f else progress.done / progress.total.toFloat() },
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
                TextButton(onClick = { FaceIndexer.cancel() }) { Text(stringResource(R.string.look_cancel)) }
            } else {
                val waiting = sources?.count { !index.isScanned(RecipeStore.keyOf(it.toString())) } ?: 0
                Text(
                    if (waiting == 0) {
                        pluralStringResource(R.plurals.people_count, listed.size, listed.size)
                    } else {
                        pluralStringResource(R.plurals.people_unanalyzed, waiting, waiting)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                if (waiting > 0) {
                    TextButton(onClick = { sources?.let { FaceIndexer.analyze(context, it) } }) { Text(stringResource(R.string.people_analyze)) }
                }
            }
            FilterChip(
                selected = showAll,
                onClick = { showAll = !showAll },
                label = { Text(stringResource(R.string.people_show_all)) },
                modifier = Modifier.padding(end = 8.dp),
            )
        }
        if (access == DevicePhotos.Access.NONE) {
            Text(
                stringResource(R.string.people_only_edited),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        when {
            sources == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            listed.isEmpty() -> Text(
                stringResource(if (analyzing != null) R.string.people_empty_yet else R.string.people_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(104.dp),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp, bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(listed, key = { it.person.id }) { summary ->
                    val picked = summary.person.id in selection
                    PersonTile(
                        summary,
                        selected = picked,
                        modifier = Modifier.combinedClickable(
                            role = Role.Button,
                            onClick = {
                                when {
                                    picked -> selection.remove(summary.person.id)
                                    selection.isNotEmpty() -> selection.add(summary.person.id)
                                    else -> open = summary.person.id
                                }
                            },
                            onLongClick = { if (!picked) selection.add(summary.person.id) },
                        ),
                    )
                }
            }
        }
    }

    if (merging) {
        // Into the person with a name, or else the one in the most photos.
        val chosen = everyone.filter { it.person.id in selection }
        val into = chosen.firstOrNull { it.person.name != null } ?: chosen.maxByOrNull { it.photos.size }
        AlertDialog(
            onDismissRequest = { merging = false },
            title = { Text(stringResource(R.string.people_merge_title)) },
            text = { Text(stringResource(R.string.people_merge_body)) },
            confirmButton = {
                TextButton(onClick = {
                    if (into != null) store.update { it.merge(into.person.id, selection.toList()) }
                    selection.clear()
                    merging = false
                }) { Text(stringResource(R.string.people_merge)) }
            },
            dismissButton = { TextButton(onClick = { merging = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
}

@Composable
private fun PersonTile(summary: PersonSummary, selected: Boolean, modifier: Modifier = Modifier) {
    val name = summary.person.name
    Column(
        modifier.fillMaxWidth().semantics {
            this.selected = selected
        },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box {
            FaceAvatar(summary.cover, 96.dp, selected)
            if (selected) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).size(24.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            name ?: stringResource(R.string.people_unnamed),
            style = MaterialTheme.typography.bodyMedium,
            color = if (name == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            pluralStringResource(R.plurals.people_photos, summary.photos.size, summary.photos.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** One person's photos, with their name and the ways to correct the grouping. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PersonPage(modifier: Modifier, personId: Long, onBack: () -> Unit, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val store = remember { FaceStore.get(context) }
    val index by store.state.collectAsStateWithLifecycle()
    val person = index.people[personId] ?: return
    // One tile per photo, with the face of this person in it.
    val faces = remember(index, personId) { index.facesOf(personId).distinctBy { it.uri }.reversed() }
    var renaming by remember { mutableStateOf(false) }
    var forgetting by remember { mutableStateOf(false) }
    var refusing by remember { mutableStateOf<FaceEntry?>(null) }

    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back)) }
            faces.firstOrNull()?.let { FaceAvatar(it, 40.dp, false) }
            Text(
                person.name ?: stringResource(R.string.people_unnamed),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            IconButton(onClick = { renaming = true }) { Icon(Icons.Outlined.Edit, stringResource(R.string.people_rename)) }
            var menu by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.more)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.people_forget)) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                        onClick = { menu = false; forgetting = true },
                    )
                }
            }
        }
        Text(
            stringResource(R.string.people_page_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        LazyVerticalGrid(
            columns = GridCells.Adaptive(96.dp),
            contentPadding = PaddingValues(bottom = 96.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(faces, key = { it.id }) { face ->
                DeviceThumbnail(
                    uri = Uri.parse(face.uri),
                    selected = false,
                    description = person.name ?: stringResource(R.string.people_unnamed),
                    modifier = Modifier.combinedClickable(
                        role = Role.Image,
                        onClick = { onOpen(Uri.parse(face.uri)) },
                        onLongClick = { refusing = face },
                    ),
                )
            }
        }
    }

    if (renaming) {
        var text by remember { mutableStateOf(person.name.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.people_rename)) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(80) },
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.people_name_hint)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    store.update { it.rename(personId, text) }
                    renaming = false
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
    refusing?.let { face ->
        AlertDialog(
            onDismissRequest = { refusing = null },
            icon = { FaceAvatar(face, 64.dp, false) },
            title = { Text(stringResource(R.string.people_not_this_title)) },
            text = { Text(stringResource(R.string.people_not_this_body)) },
            confirmButton = {
                TextButton(onClick = {
                    store.update { it.notThisPerson(face.id) }
                    refusing = null
                }) { Text(stringResource(R.string.people_not_this)) }
            },
            dismissButton = { TextButton(onClick = { refusing = null }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text(stringResource(R.string.people_forget)) },
            text = { Text(stringResource(R.string.people_forget_body)) },
            confirmButton = {
                TextButton(onClick = {
                    forgetting = false
                    onBack()
                    store.update { it.forget(personId) }
                }) { Text(stringResource(R.string.people_forget_confirm)) }
            },
            dismissButton = { TextButton(onClick = { forgetting = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
}

/** The face [face], cut out of its photo, in a circle. */
@Composable
private fun FaceAvatar(face: FaceEntry, size: Dp, selected: Boolean) {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(FacePictures.cached(face), face.id) {
        if (value == null) value = withContext(Dispatchers.IO) { FacePictures.load(context, face) }
    }
    Box(
        Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, CircleShape) else Modifier),
    ) {
        picture?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().aspectRatio(1f))
        }
    }
}

/** The faces cut out of their photos, kept while scrolling. */
private object FacePictures {
    private const val PHOTO = 512
    private const val SIDE = 192
    private val cache = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 32).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.allocationByteCount
    }

    fun cached(face: FaceEntry): Bitmap? = cache.get(face.id)

    fun load(context: Context, face: FaceEntry): Bitmap? {
        cached(face)?.let { return it }
        val photo = FaceIndexer.picture(context, Uri.parse(face.uri), PHOTO) ?: return null
        var out: Bitmap? = null
        try {
            // A square around the face, half as large again, so the hair and chin show.
            val (l, t, r, b) = face.box.toList()
            val cx = (l + r) / 2 * photo.width
            val cy = (t + b) / 2 * photo.height
            val side = max((r - l) * photo.width, (b - t) * photo.height) * 1.5f
            val half = (side / 2).coerceAtMost(minOf(photo.width, photo.height) / 2f)
            val left = (cx - half).roundToInt().coerceIn(0, max(0, photo.width - 1))
            val top = (cy - half).roundToInt().coerceIn(0, max(0, photo.height - 1))
            val w = (2 * half).roundToInt().coerceIn(1, photo.width - left)
            val h = (2 * half).roundToInt().coerceIn(1, photo.height - top)
            val crop = Bitmap.createBitmap(photo, left, top, w, h)
            val scaled = Bitmap.createScaledBitmap(crop, SIDE, SIDE, true)
            if (crop !== scaled && crop !== photo) crop.recycle()
            out = scaled
            cache.put(face.id, scaled)
            return scaled
        } finally {
            // The cut-out can be the photo itself when the face fills it.
            if (out !== photo) photo.recycle()
        }
    }
}
