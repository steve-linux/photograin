// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.LruCache
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.steve_linux.photograin.R
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BurstMode
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sell
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.data.CatalogStore
import io.github.steve_linux.photograin.data.ContentIndexer
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.ui.catalog.AlbumPickerDialog
import io.github.steve_linux.photograin.ui.catalog.KeywordsDialog
import io.github.steve_linux.photograin.ui.catalog.rememberContentTerms
import io.github.steve_linux.photograin.ui.culling.CullingScreen
import io.github.steve_linux.photograin.data.DevicePhotos
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.model.DevicePhoto
import io.github.steve_linux.photograin.model.Gallery
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * The photos on the phone, by day, as a photo app's timeline. The permission to read them is
 * asked here and only here; without it the tab explains why and offers the system picker.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun GalleryTab(
    modifier: Modifier,
    onOpen: (Uri) -> Unit,
    onOpenPicker: () -> Unit,
    onBatch: (List<Uri>) -> Unit,
) {
    val context = LocalContext.current
    var access by remember { mutableStateOf(DevicePhotos.access(context)) }
    var refresh by remember { mutableIntStateOf(0) }
    // Access can change in the system settings while the app is in the background.
    LifecycleResumeEffect(Unit) {
        val now = DevicePhotos.access(context)
        if (now != access) access = now
        refresh++
        onPauseOrDispose { }
    }
    var denied by rememberSaveable { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = DevicePhotos.access(context)
        denied = access == DevicePhotos.Access.NONE
        refresh++
    }
    if (access == DevicePhotos.Access.NONE) {
        GalleryAccess(modifier, denied, onAllow = { request.launch(DevicePhotos.permissions) }, onOpenPicker = onOpenPicker)
        return
    }
    val photos by produceState<List<DevicePhoto>?>(null, access, refresh) {
        value = withContext(Dispatchers.IO) { DevicePhotos.query(context) }
    }
    var album by rememberSaveable { mutableStateOf<String?>(null) }
    val selection = remember { mutableStateListOf<String>() }
    val all = photos.orEmpty()
    val albums = remember(all) { Gallery.albums(all) }
    val catalog by CatalogStore.get(context).state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val contentTerms = rememberContentTerms()
    // Searching looks at the file name, the folder, the keywords, the albums and what the photo shows.
    val found = remember(all, query, catalog) {
        val words = Catalog.normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) all else all.filter { photo ->
            val text = Catalog.normalize(
                photo.name + " " + photo.album + " " + catalog.searchText(RecipeStore.keyOf(photo.uri), photo.uri, contentTerms),
            )
            words.all { it in text }
        }
    }
    val days = remember(found, album) { Gallery.days(found, album?.takeIf { it in albums }, ZoneId.systemDefault()) }
    var dialog by remember { mutableStateOf<GalleryDialog?>(null) }
    // The photos assisted culling looks at: the selected ones, or those the Gallery shows.
    var culling by remember { mutableStateOf<List<DevicePhoto>?>(null) }
    culling?.let { list ->
        CullingScreen(
            photos = list,
            onOpen = { uri ->
                culling = null
                onOpen(uri)
            },
            onDismiss = {
                culling = null
                refresh++
            },
        )
    }
    val analyzing by ContentIndexer.progress.collectAsStateWithLifecycle()
    val canAnalyze = remember(analyzing) { ContentIndexer.isAvailable(context) }
    val today = remember { LocalDate.now() }
    val dateFormat = remember { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL) }
    // Four photos a row to start; two fingers change it.
    val columns = rememberSaveable { mutableIntStateOf(4) }

    Column(modifier) {
        if (selection.isNotEmpty()) {
            SelectionBar(
                count = selection.size,
                onCancel = { selection.clear() },
                onBatch = {
                    onBatch(selection.map(Uri::parse))
                    selection.clear()
                },
                onAlbum = { dialog = GalleryDialog.ALBUM },
                onKeywords = { dialog = GalleryDialog.KEYWORDS },
                onAnalyze = if (canAnalyze) ({ ContentIndexer.analyze(context, selection.map(Uri::parse), again = true) }) else null,
            )
        }
        when (dialog) {
            GalleryDialog.ALBUM -> AlbumPickerDialog(selection.map(Uri::parse)) { dialog = null }
            GalleryDialog.KEYWORDS -> KeywordsDialog(selection.map(Uri::parse)) { dialog = null }
            null -> Unit
        }
        if (searching) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = { Text(stringResource(R.string.gallery_search_hint)) },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = {
                    IconButton(onClick = { query = ""; searching = false }) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.library_clear_search))
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val progress = analyzing
            if (progress != null) {
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(
                        stringResource(R.string.gallery_analyzing, progress.done, progress.total),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LinearProgressIndicator(
                        progress = { if (progress.total == 0) 0f else progress.done / progress.total.toFloat() },
                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    )
                }
                TextButton(onClick = { ContentIndexer.cancel() }) { Text(stringResource(R.string.look_cancel)) }
            } else {
                val unanalyzed = days.sumOf { d -> d.photos.count { catalog.content(RecipeStore.keyOf(it.uri)) == null } }
                Text(
                    when {
                        !canAnalyze -> stringResource(R.string.gallery_analyze_needs_pack)
                        unanalyzed == 0 -> stringResource(R.string.gallery_analyzed_all)
                        else -> pluralStringResource(R.plurals.gallery_unanalyzed, unanalyzed, unanalyzed)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(start = 8.dp),
                )
                if (canAnalyze && unanalyzed > 0) {
                    TextButton(onClick = {
                        ContentIndexer.analyze(context, days.flatMap { d -> d.photos.map { Uri.parse(it.uri) } })
                    }) { Text(stringResource(R.string.gallery_analyze)) }
                }
            }
            IconButton(onClick = {
                val chosen = selection.toSet()
                val shown = days.flatMap { it.photos }
                culling = (if (chosen.isEmpty()) shown else shown.filter { it.uri in chosen }).take(CULLING_MAX)
                selection.clear()
            }, enabled = days.isNotEmpty()) {
                Icon(Icons.Outlined.BurstMode, stringResource(R.string.culling_title))
            }
            if (!searching) {
                IconButton(onClick = { searching = true }) { Icon(Icons.Outlined.Search, stringResource(R.string.gallery_search)) }
            }
        }
        if (access == DevicePhotos.Access.PARTIAL) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.gallery_partial), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { request.launch(DevicePhotos.permissions) }) { Text(stringResource(R.string.gallery_choose_more)) }
                }
            }
        }
        if (albums.size > 1) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = album == null, onClick = { album = null }, label = { Text(stringResource(R.string.gallery_all)) })
                for (name in albums) {
                    FilterChip(selected = album == name, onClick = { album = name }, label = { Text(name) })
                }
            }
        }
        when {
            photos == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            days.isEmpty() -> Text(
                stringResource(if (query.isNotBlank()) R.string.library_empty else R.string.gallery_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp),
            )
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(columns.intValue),
                contentPadding = PaddingValues(bottom = 96.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.fillMaxSize().pinchColumns(columns),
            ) {
                for (day in days) {
                    item(key = "day ${day.date}", span = { GridItemSpan(maxLineSpan) }) {
                        val label = when (Gallery.label(day.date, today)) {
                            Gallery.DayLabel.TODAY -> stringResource(R.string.gallery_today)
                            Gallery.DayLabel.YESTERDAY -> stringResource(R.string.gallery_yesterday)
                            Gallery.DayLabel.DATE -> day.date.format(dateFormat)
                        }
                        Text(
                            label,
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 6.dp),
                        )
                    }
                    items(day.photos, key = { it.uri }) { photo ->
                        val picked = photo.uri in selection
                        DeviceThumbnail(
                            uri = Uri.parse(photo.uri),
                            selected = picked,
                            description = photo.name,
                            modifier = Modifier.combinedClickable(
                                role = Role.Image,
                                onClick = {
                                    when {
                                        picked -> selection.remove(photo.uri)
                                        selection.isNotEmpty() -> selection.add(photo.uri)
                                        else -> onOpen(Uri.parse(photo.uri))
                                    }
                                },
                                onLongClick = { if (!picked) selection.add(photo.uri) },
                            ),
                        )
                    }
                }
            }
        }
    }
}

private enum class GalleryDialog { ALBUM, KEYWORDS }

/** Assisted culling looks at most at this many photos, the newest: a few minutes of measuring the first time. */
private const val CULLING_MAX = 1500

@Composable
private fun SelectionBar(
    count: Int,
    onCancel: () -> Unit,
    onBatch: () -> Unit,
    onAlbum: () -> Unit,
    onKeywords: () -> Unit,
    onAnalyze: (() -> Unit)?,
) {
    Surface(color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                pluralStringResource(R.plurals.gallery_selected, count, count),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onAlbum) { Icon(Icons.Outlined.PhotoAlbum, stringResource(R.string.album_add)) }
            IconButton(onClick = onKeywords) { Icon(Icons.Outlined.Sell, stringResource(R.string.keywords)) }
            if (onAnalyze != null) {
                IconButton(onClick = onAnalyze) { Icon(Icons.Outlined.AutoAwesome, stringResource(R.string.gallery_analyze_selected)) }
            }
            IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, stringResource(R.string.look_cancel)) }
            Button(onClick = onBatch) { Text(stringResource(R.string.gallery_edit_together)) }
        }
    }
}

/** Why the Gallery needs access, the button that asks for it, and the way that needs none. */
@Composable
private fun GalleryAccess(modifier: Modifier, denied: Boolean, onAllow: () -> Unit, onOpenPicker: () -> Unit) {
    val context = LocalContext.current
    Column(
        modifier.padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.gallery_access_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (denied) R.string.gallery_access_denied else R.string.gallery_access_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        if (denied) {
            // Once refused, Android does not ask again: only the app's settings can change it.
            Button(onClick = { openAppSettings(context) }) { Text(stringResource(R.string.gallery_open_settings)) }
            TextButton(onClick = onAllow) { Text(stringResource(R.string.gallery_ask_again)) }
        } else {
            Button(onClick = onAllow) { Text(stringResource(R.string.gallery_allow)) }
        }
        TextButton(onClick = onOpenPicker) { Text(stringResource(R.string.gallery_use_picker)) }
    }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

/** A square thumbnail of a photo on the phone, with a check mark when selected. */
@Composable
internal fun DeviceThumbnail(uri: Uri, selected: Boolean, description: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val thumb: Bitmap? by produceState<Bitmap?>(DeviceThumbnails.cached(uri), uri) {
        if (value == null) value = withContext(Dispatchers.IO) { DeviceThumbnails.load(context, uri) }
    }
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary) else Modifier)
            .semantics {
                contentDescription = description
                this.selected = selected
            },
    ) {
        thumb?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (selected) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape),
            )
        }
    }
}

/** Small thumbnails from the system's own cache where there is one, kept while scrolling. */
internal object DeviceThumbnails {
    private const val SIZE = 256
    private val cache = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 16).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }

    fun cached(uri: Uri): Bitmap? = cache.get(uri.toString())

    fun load(context: Context, uri: Uri): Bitmap? {
        cached(uri)?.let { return it }
        val bitmap = runCatching {
            if (Build.VERSION.SDK_INT >= 29) {
                context.contentResolver.loadThumbnail(uri, Size(SIZE, SIZE), null)
            } else {
                ImageLoader.thumbnail(context, uri, SIZE)
            }
        }.getOrNull() ?: ImageLoader.thumbnail(context, uri, SIZE)
        bitmap?.let { cache.put(uri.toString(), it) }
        return bitmap
    }
}
