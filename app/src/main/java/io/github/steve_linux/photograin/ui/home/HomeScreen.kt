// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.home

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material3.Checkbox
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Face
import io.github.steve_linux.photograin.ui.people.PeopleTab
import androidx.compose.material.icons.outlined.Map as MapIcon
import io.github.steve_linux.photograin.ui.map.MapTab
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.steve_linux.photograin.data.DevicePhotos
import io.github.steve_linux.photograin.model.DevicePhoto
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.HdrStrong
import androidx.compose.material.icons.outlined.Panorama
import androidx.compose.material.icons.outlined.ImageNotSupported
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Card
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import io.github.steve_linux.photograin.R
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material.icons.outlined.PhotoAlbum
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import io.github.steve_linux.photograin.data.CatalogStore
import io.github.steve_linux.photograin.data.ContentEmbedder
import io.github.steve_linux.photograin.data.ContentIndexer
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.model.Album
import io.github.steve_linux.photograin.ui.catalog.rememberContentTerms
import io.github.steve_linux.photograin.model.ContentVocabulary
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.data.FocusStacker
import io.github.steve_linux.photograin.data.HdrMerger
import io.github.steve_linux.photograin.data.PanoramaStitcher
import io.github.steve_linux.photograin.data.ImageLoader
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.RecipeStore
import io.github.steve_linux.photograin.data.SamePhoto
import io.github.steve_linux.photograin.data.RecipeVersion
import io.github.steve_linux.photograin.ui.editor.versionLabel
import io.github.steve_linux.photograin.ui.editor.QuickAction
import io.github.steve_linux.photograin.ui.guide.guideHighlights
import io.github.steve_linux.photograin.ui.theme.PhotoWorkspaceTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.steve_linux.photograin.ui.components.horizontalScrollWithHint
import io.github.steve_linux.photograin.ui.components.HintedLazyRow
/** The places of the start screen, as tabs along the bottom like Lightroom's. */
enum class HomeTab { HOME, LIBRARY, GALLERY, PEOPLE, MAP }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    recents: List<Uri>,
    minimumRating: Int,
    onMinimumRating: (Int) -> Unit,
    onOpenPicker: () -> Unit,
    onOpen: (uri: Uri, version: Int) -> Unit,
    onQuickAction: (QuickAction) -> Unit,
    onBatch: () -> Unit,
    onHdr: () -> Unit,
    onFocus: () -> Unit,
    onPanorama: () -> Unit,
    onCamera: () -> Unit,
    onVideo: () -> Unit,
    onBatchPhotos: (List<Uri>) -> Unit,
    showTip: Boolean,
    onDismissTip: () -> Unit,
    onSettings: () -> Unit,
    onGuide: (topic: Int?) -> Unit,
) {
    PhotoWorkspaceTheme {
        // A first start lands on Home; once there are edits, on them, like Lightroom's library.
        var tab by rememberSaveable { mutableStateOf(HomeTab.HOME) }
        var comparing by rememberSaveable { mutableStateOf(false) }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    expandedHeight = 52.dp,
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    title = {
                        Text(
                            stringResource(
                                when (tab) {
                                    HomeTab.HOME -> R.string.app_name
                                    HomeTab.LIBRARY -> R.string.home_tab_library
                                    HomeTab.GALLERY -> R.string.home_tab_gallery
                                    HomeTab.PEOPLE -> R.string.home_tab_people
                                    HomeTab.MAP -> R.string.home_tab_map
                                },
                            ),
                            style = MaterialTheme.typography.titleLarge,
                        )
                    },
                    actions = {
                        if (tab == HomeTab.LIBRARY && recents.isNotEmpty()) {
                            IconButton(onClick = { comparing = !comparing }) {
                                Icon(
                                    if (comparing) Icons.Outlined.GridView else Icons.Outlined.Compare,
                                    contentDescription = stringResource(
                                        if (comparing) R.string.home_show_grid else R.string.home_show_compare,
                                    ),
                                )
                            }
                        }
                        IconButton(onClick = onCamera) {
                            Icon(Icons.Outlined.PhotoCamera, contentDescription = stringResource(R.string.camera_title))
                        }
                        IconButton(onClick = onSettings) {
                            Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings_title))
                        }
                        // The less used actions wait in a menu, so the bar stays as light as Lightroom's.
                        var menu by remember { mutableStateOf(false) }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more))
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.video_edit)) },
                                    leadingIcon = { Icon(Icons.Outlined.Movie, contentDescription = null) },
                                    onClick = { menu = false; onVideo() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.home_batch)) },
                                    leadingIcon = { Icon(Icons.Outlined.Collections, contentDescription = null) },
                                    onClick = { menu = false; onBatch() },
                                )
                                if (HdrMerger.available) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_hdr)) },
                                        leadingIcon = { Icon(Icons.Outlined.HdrStrong, contentDescription = null) },
                                        onClick = { menu = false; onHdr() },
                                    )
                                }
                                if (FocusStacker.available) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_focus)) },
                                        leadingIcon = { Icon(Icons.Outlined.CenterFocusStrong, contentDescription = null) },
                                        onClick = { menu = false; onFocus() },
                                    )
                                }
                                if (PanoramaStitcher.available) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.home_panorama)) },
                                        leadingIcon = { Icon(Icons.Outlined.Panorama, contentDescription = null) },
                                        onClick = { menu = false; onPanorama() },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.guide_title)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null) },
                                    onClick = { menu = false; onGuide(null) },
                                )
                            }
                        }
                    },
                )
            },
            bottomBar = { HomeTabBar(tab) { tab = it } },
            floatingActionButton = {
                // One round "+" that adds a photo from anywhere, as in Lightroom; not over the map,
                // where it would hide the markers and the photo strip.
                if (tab != HomeTab.MAP) FloatingActionButton(
                    onClick = onOpenPicker,
                    shape = CircleShape,
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.open_photo))
                }
            },
        ) { padding ->
            val content = Modifier.fillMaxSize().padding(padding)
            val context = LocalContext.current
            val hasAlbums = CatalogStore.get(context).state.collectAsStateWithLifecycle().value.albums.isNotEmpty()
            when (tab) {
                HomeTab.HOME -> HomeOverview(
                    modifier = content,
                    recents = recents,
                    onOpen = onOpen,
                    onOpenPicker = onOpenPicker,
                    onQuickAction = onQuickAction,
                    onCamera = onCamera,
                    onVideo = onVideo,
                    onShowTab = { tab = it },
                    showTip = showTip,
                    onDismissTip = onDismissTip,
                    onGuide = onGuide,
                )
                HomeTab.LIBRARY -> if (recents.isEmpty() && !hasAlbums) {
                    EmptyLibrary(content, onOpenPicker)
                } else {
                    LibraryTab(content, recents, minimumRating, onMinimumRating, onOpen, comparing)
                }
                HomeTab.GALLERY -> GalleryTab(
                    modifier = content,
                    onOpen = { onOpen(it, 1) },
                    onOpenPicker = onOpenPicker,
                    onBatch = onBatchPhotos,
                )
                HomeTab.PEOPLE -> PeopleTab(
                    modifier = content,
                    recents = recents,
                    onOpen = { onOpen(it, 1) },
                    onSettings = onSettings,
                )
                HomeTab.MAP -> MapTab(
                    modifier = content,
                    recents = recents,
                    onOpen = { onOpen(it, 1) },
                )
            }
        }
    }
}

@Composable
private fun HomeTabBar(selected: HomeTab, onSelect: (HomeTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(colors.surface).navigationBarsPadding()) {
        HorizontalDivider(color = colors.outlineVariant)
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (tab in HomeTab.entries) {
                val active = tab == selected
                val (icon, label) = when (tab) {
                    HomeTab.HOME -> Icons.Outlined.Home to R.string.home_tab_home
                    HomeTab.LIBRARY -> Icons.Outlined.PhotoLibrary to R.string.home_tab_library
                    HomeTab.GALLERY -> Icons.Outlined.Smartphone to R.string.home_tab_gallery
                    HomeTab.PEOPLE -> Icons.Outlined.Face to R.string.home_tab_people
                    HomeTab.MAP -> Icons.Outlined.MapIcon to R.string.home_tab_map
                }
                Column(
                    Modifier.weight(1f).heightIn(min = 56.dp)
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(tab) })
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = if (active) colors.primary else colors.onSurfaceVariant)
                    Text(
                        stringResource(label),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active) colors.onSurface else colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * The start page, laid out like Lightroom's Home: your edits, the photos just taken, ways to
 * start an edit, then short lessons. Each row ends with an arrow tile that opens the full list.
 */
@Composable
private fun HomeOverview(
    modifier: Modifier,
    recents: List<Uri>,
    onOpen: (uri: Uri, version: Int) -> Unit,
    onOpenPicker: () -> Unit,
    onQuickAction: (QuickAction) -> Unit,
    onCamera: () -> Unit,
    onVideo: () -> Unit,
    onShowTab: (HomeTab) -> Unit,
    showTip: Boolean,
    onDismissTip: () -> Unit,
    onGuide: (topic: Int?) -> Unit,
) {
    val context = LocalContext.current
    // Only shown when access was already given: the Gallery tab is where it is asked.
    var access by remember { mutableStateOf(DevicePhotos.access(context)) }
    LifecycleResumeEffect(Unit) {
        access = DevicePhotos.access(context)
        onPauseOrDispose { }
    }
    val latest by produceState<List<DevicePhoto>>(emptyList(), access) {
        value = withContext(Dispatchers.IO) { DevicePhotos.query(context, HOME_STRIP) }
    }
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(top = 4.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Your edits.
        Column {
            SectionHeader(R.string.home_continue, onMore = if (recents.isEmpty()) null else ({ onShowTab(HomeTab.LIBRARY) }))
            if (recents.isEmpty()) {
                FirstEditCard(onOpenPicker, Modifier.padding(horizontal = 16.dp))
            } else {
                HintedLazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(recents.take(HOME_STRIP), key = { it.toString() }) { uri ->
                        RecentThumbnail(
                            uri,
                            onClick = { onOpen(uri, 1) },
                            modifier = Modifier.width(HOME_TILE).clip(RoundedCornerShape(4.dp)),
                        )
                    }
                    item(key = "more") { MoreTile { onShowTab(HomeTab.LIBRARY) } }
                }
            }
        }
        // Recent photos on the phone.
        Column {
            val shown = access != DevicePhotos.Access.NONE && latest.isNotEmpty()
            SectionHeader(R.string.home_from_phone, onMore = { onShowTab(HomeTab.GALLERY) })
            if (shown) {
                HintedLazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(latest, key = { it.uri }) { photo ->
                        DeviceThumbnail(
                            Uri.parse(photo.uri), selected = false, description = photo.name,
                            modifier = Modifier.width(HOME_TILE).clip(RoundedCornerShape(4.dp))
                                .clickable { onOpen(Uri.parse(photo.uri), 1) },
                        )
                    }
                    item(key = "more") { MoreTile { onShowTab(HomeTab.GALLERY) } }
                }
            } else {
                // Points at the Gallery rather than asking from here.
                Card(
                    onClick = { onShowTab(HomeTab.GALLERY) },
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Smartphone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(16.dp))
                        Column {
                            Text(stringResource(R.string.home_gallery_title), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.home_gallery_body), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        // Ways to start an edit: each asks for the photo next.
        Column {
            SectionHeader(R.string.home_start_editing, onMore = null)
            HintedLazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "open") {
                    StartCard(Icons.Outlined.AddPhotoAlternate, R.string.open_photo, onOpenPicker)
                }
                item(key = "camera") {
                    StartCard(Icons.Outlined.PhotoCamera, R.string.camera_title, onCamera)
                }
                item(key = "video") {
                    StartCard(Icons.Outlined.Movie, R.string.video_edit, onVideo)
                }
                items(QuickAction.availableEntries(), key = { it.name }) { action ->
                    StartCard(action.icon, action.label) { onQuickAction(action) }
                }
            }
        }
        // Short lessons, each opening the guide on its topic.
        Column {
            SectionHeader(R.string.home_learn, onMore = { onGuide(null) })
            HintedLazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(guideHighlights(), key = { it.second }) { (icon, title) ->
                    LessonCard(icon, title) { onGuide(title) }
                }
            }
        }
        if (showTip) Box(Modifier.padding(horizontal = 16.dp)) { PresetTip(onDismissTip) }
    }
}

/** A row title; with [onMore], a chevron that opens the whole list, as in Lightroom. */
@Composable
private fun SectionHeader(@StringRes title: Int, onMore: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onMore != null) Modifier.clickable(onClick = onMore) else Modifier)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        if (onMore != null) {
            Icon(
                Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = stringResource(R.string.home_see_all),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The last tile of a row: an arrow to the full list. */
@Composable
private fun MoreTile(onClick: () -> Unit) {
    Box(
        Modifier.width(HOME_TILE).aspectRatio(1f).clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.AutoMirrored.Outlined.ArrowForward, contentDescription = null)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.home_see_all), style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** What Your edits shows before the first edit: one button to pick a photo. */
@Composable
private fun FirstEditCard(onOpenPicker: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResource(R.string.home_empty_title), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.home_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onOpenPicker) {
                Icon(Icons.Outlined.AddPhotoAlternate, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.open_photo))
            }
        }
    }
}

/** A way to start an edit: a large icon over its name. */
@Composable
private fun StartCard(icon: ImageVector, @StringRes label: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = Modifier.width(128.dp).height(96.dp),
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(label), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A lesson of the guide. */
@Composable
private fun LessonCard(icon: ImageVector, @StringRes title: Int, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.width(168.dp).height(112.dp),
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            Text(stringResource(title), style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val HOME_TILE = 112.dp

@Composable
private fun EmptyLibrary(modifier: Modifier, onOpenPicker: () -> Unit) {
    Column(
        modifier.padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.library_none_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.library_none_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenPicker) { Text(stringResource(R.string.open_photo)) }
    }
}

private const val HOME_STRIP = 15

/** Every edited photo, each version its own tile, with search, filters and sorting. */
@Composable
private fun LibraryTab(
    modifier: Modifier,
    recents: List<Uri>,
    minimumRating: Int,
    onMinimumRating: (Int) -> Unit,
    onOpen: (uri: Uri, version: Int) -> Unit,
    comparing: Boolean,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf(PhotoLibraryQuery.Sort.RECENT) }
    var status by rememberSaveable { mutableStateOf(PhotoLibraryQuery.Status.ALL) }
    var flagFilter by rememberSaveable { mutableStateOf(PhotoLibraryQuery.FlagFilter.ALL) }
    // Kept as the filter's bit mask, which survives a restart of the activity as a plain number.
    var labelMask by rememberSaveable { mutableIntStateOf(0) }
    val labelFilter = PhotoLibraryQuery.LabelFilter(labelMask)
    val context = LocalContext.current
    val catalogStore = remember { CatalogStore.get(context) }
    val catalog by catalogStore.state.collectAsStateWithLifecycle()
    var albumId by rememberSaveable { mutableStateOf<String?>(null) }
    val album = albumId?.let(catalog::album)
    // The recent edits, or the photos of the album chosen.
    val sources = remember(recents, album?.photos) { album?.photos?.map(Uri::parse) ?: recents }
    // What the recent edits show is found in the background, if the masks pack is there.
    LaunchedEffect(sources) { ContentIndexer.analyze(context, sources) }
    // Each version of a photo gets its own tile, as Darktable shows duplicates.
    val loadedEntries by produceState<List<HomeEntry>?>(null, sources) {
        value = null
        value = withContext(Dispatchers.IO) {
            val store = RecipeStore(context)
            sources.flatMap { uri ->
                val versions = store.versions(uri)
                val name = ImageLoader.queryName(context, uri) ?: SamePhoto.known(context, uri)?.name ?: uri.lastPathSegment.orEmpty()
                versions.map { version ->
                    HomeEntry(uri, version, versions.size, name, (store.load(uri, version.id) ?: EditState()) != EditState())
                }
            }
        }
    }
    // The home screen is entered again after the editor closes, so ratings are read afresh.
    val ratings = remember(context, sources) {
        val preferences = Preferences(context)
        sources.associateWith(preferences::rating)
    }
    val flags = remember(context, sources) {
        val preferences = Preferences(context)
        sources.associateWith(preferences::flag)
    }
    val labels = remember(context, sources) {
        val preferences = Preferences(context)
        sources.associateWith(preferences::label)
    }
    val contentTerms = rememberContentTerms()
    val packs by ModelPacks.state.collectAsStateWithLifecycle()
    val vocabulary by produceState<ContentVocabulary?>(null, packs) {
        value = withContext(Dispatchers.IO) { ContentEmbedder.vocabulary(context) }
    }
    val entries = loadedEntries.orEmpty()
    val versionNames = entries.map { it.version.name ?: stringResource(R.string.version_number, it.version.id) }
    val metadata = remember(entries, ratings, flags, labels, versionNames, catalog) {
        entries.mapIndexed { i, entry ->
            PhotoLibraryQuery.Entry(
                entry.key, entry.name, versionNames[i], ratings[entry.uri] ?: 0, entry.edited,
                flags[entry.uri] ?: PhotoLibraryQuery.Flag.NONE,
                catalog.searchText(CatalogStore.keyOf(entry.uri), entry.uri.toString(), contentTerms),
                labels[entry.uri] ?: PhotoLibraryQuery.ColorLabel.NONE,
                catalog.concepts(CatalogStore.keyOf(entry.uri)),
            )
        }
    }
    val visible = remember(entries, metadata, query, minimumRating, status, sort, flagFilter, labelMask, vocabulary) {
        val byKey = entries.associateBy { it.key }
        PhotoLibraryQuery.apply(metadata, query, minimumRating, status, sort, flagFilter, labelFilter, vocabulary)
            .map { byKey.getValue(it.key) }
    }
    // Three photos a row to start, like Lightroom; two fingers change it.
    val columns = rememberSaveable { mutableIntStateOf(3) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.intValue),
        contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 88.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier.pinchColumns(columns),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            AlbumRow(catalog.albums, albumId, onSelect = { albumId = it }, onCreate = { name -> albumId = catalogStore.createAlbum(name) })
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    album?.name ?: stringResource(R.string.recent_edits),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                if (album != null) AlbumMenu(album, onDeleted = { albumId = null })
                RatingFilter(minimumRating, onMinimumRating)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(Modifier.padding(horizontal = 8.dp)) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.library_search)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.library_clear_search))
                    } },
                )
                Row(Modifier.horizontalScrollWithHint(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LibraryStatusFilter(status) { status = it }
                    LibraryFlagFilter(flagFilter) { flagFilter = it }
                    LibraryLabelFilter(labelFilter) { labelMask = it.mask }
                    LibrarySortFilter(sort) { sort = it }
                    if (query.isNotBlank() || minimumRating > 0 || status != PhotoLibraryQuery.Status.ALL ||
                        sort != PhotoLibraryQuery.Sort.RECENT || flagFilter != PhotoLibraryQuery.FlagFilter.ALL ||
                        !labelFilter.isAll
                    ) {
                        TextButton(onClick = {
                            query = ""
                            status = PhotoLibraryQuery.Status.ALL
                            sort = PhotoLibraryQuery.Sort.RECENT
                            flagFilter = PhotoLibraryQuery.FlagFilter.ALL
                            labelMask = 0
                            onMinimumRating(0)
                        }) {
                            Text(stringResource(R.string.library_reset_filters))
                        }
                    }
                }
                if (loadedEntries != null) Text(stringResource(R.string.library_results, visible.size, entries.size),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
        if (loadedEntries == null) {
            item(span = { GridItemSpan(maxLineSpan) }) { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        } else if (visible.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(if (album != null && album.photos.isEmpty()) R.string.album_empty else R.string.library_empty),
                    Modifier.padding(12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else if (comparing) {
            item(span = { GridItemSpan(maxLineSpan) }) { CompareHeader() }
            items(visible, key = { "compare ${it.key}" }, span = { GridItemSpan(maxLineSpan) }) { entry ->
                CompareRow(entry, ratings[entry.uri] ?: 0, labels[entry.uri] ?: PhotoLibraryQuery.ColorLabel.NONE) { onOpen(entry.uri, entry.version.id) }
            }
        } else {
            items(visible, key = { it.key }) { entry ->
                val stars = ratings[entry.uri] ?: 0
                val flag = flags[entry.uri] ?: PhotoLibraryQuery.Flag.NONE
                val label = labels[entry.uri] ?: PhotoLibraryQuery.ColorLabel.NONE
                Column {
                    if (entry.count > 1) {
                        VersionTile(entry, stars, flag, label) { onOpen(entry.uri, entry.version.id) }
                    } else {
                        RecentThumbnail(entry.uri, onClick = { onOpen(entry.uri, 1) }, modifier = Modifier, rating = stars, flag = flag, label = label)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f).padding(4.dp))
                        if (album != null) {
                            // Taking a photo out of the album leaves the photo and its edits alone.
                            IconButton(onClick = { catalogStore.removeFromAlbum(album.id, listOf(entry.uri)) }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Outlined.RemoveCircleOutline, stringResource(R.string.album_remove_photo), Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}


@Composable
private fun RatingFilter(minimumRating: Int, onMinimumRating: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = minimumRating > 0,
            onClick = { open = true },
            label = {
                Text(
                    if (minimumRating == 0) stringResource(R.string.home_rating_filter)
                    else pluralStringResource(R.plurals.home_rating_at_least, minimumRating, minimumRating),
                )
            },
            leadingIcon = { Icon(Icons.Outlined.FilterList, contentDescription = null, Modifier.size(18.dp)) },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (min in 0..5) {
                val label = if (min == 0) stringResource(R.string.home_rating_all)
                else pluralStringResource(R.plurals.home_rating_at_least, min, min)
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        onMinimumRating(min)
                        open = false
                    },
                )
            }
        }
    }
}

@Composable
private fun RatingBadge(
    rating: Int,
    modifier: Modifier = Modifier,
    flag: PhotoLibraryQuery.Flag = PhotoLibraryQuery.Flag.NONE,
    label: PhotoLibraryQuery.ColorLabel = PhotoLibraryQuery.ColorLabel.NONE,
) {
    if (rating == 0 && flag == PhotoLibraryQuery.Flag.NONE && label == PhotoLibraryQuery.ColorLabel.NONE) return
    val stars = if (rating == 0) "" else pluralStringResource(R.plurals.photo_rating_stars, rating, rating)
    val flagged = when (flag) {
        PhotoLibraryQuery.Flag.NONE -> ""
        PhotoLibraryQuery.Flag.PICK -> stringResource(R.string.photo_flag_pick)
        PhotoLibraryQuery.Flag.REJECT -> stringResource(R.string.photo_flag_reject)
    }
    val labelled = if (label == PhotoLibraryQuery.ColorLabel.NONE) "" else stringResource(colorLabelName(label))
    val description = listOf(labelled, flagged, stars).filter { it.isNotEmpty() }.joinToString(", ")
    Row(
        modifier.clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surface)
            .clearAndSetSemantics { contentDescription = description }
            .padding(horizontal = 5.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        if (label != PhotoLibraryQuery.ColorLabel.NONE) ColorLabelDot(label, 10.dp)
        when (flag) {
            PhotoLibraryQuery.Flag.PICK ->
                Icon(Icons.Filled.Flag, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
            PhotoLibraryQuery.Flag.REJECT ->
                Icon(Icons.Outlined.Block, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.error)
            PhotoLibraryQuery.Flag.NONE -> Unit
        }
        if (rating > 0) {
            Icon(Icons.Filled.Star, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.photo_rating_number, rating), style = MaterialTheme.typography.labelSmall)
        }
    }
}

/** Explains where presets are saved, which new users rarely find on their own. */
@Composable
private fun PresetTip(onDismiss: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Lightbulb, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.home_tip_title), style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(8.dp))
            // {icon} in the text stands for the editor's compare button, drawn inline.
            val body = stringResource(R.string.home_tip_body)
            val text = buildAnnotatedString {
                val parts = body.split("{icon}", limit = 2)
                append(parts[0])
                if (parts.size == 2) {
                    appendInlineContent(COMPARE_ICON, "[compare]")
                    append(parts[1])
                }
            }
            val iconContent = mapOf(
                COMPARE_ICON to InlineTextContent(
                    Placeholder(1.3.em, 1.3.em, PlaceholderVerticalAlign.TextCenter),
                ) { Icon(Icons.Outlined.Compare, contentDescription = stringResource(R.string.compare)) },
            )
            Text(
                text,
                inlineContent = iconContent,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp),
            )
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(R.string.home_tip_dismiss))
            }
        }
    }
}

private const val COMPARE_ICON = "compare"

@Composable
internal fun RecentThumbnail(
    uri: Uri,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.clip(RoundedCornerShape(8.dp)),
    rating: Int = 0,
    flag: PhotoLibraryQuery.Flag = PhotoLibraryQuery.Flag.NONE,
    label: PhotoLibraryQuery.ColorLabel = PhotoLibraryQuery.ColorLabel.NONE,
) {
    val context = LocalContext.current
    // The edited photo, as Lightroom shows it; the original until that is ready or without edits.
    var missing by remember(uri) { mutableStateOf(false) }
    val thumb: Bitmap? by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { ImageLoader.thumbnail(context, uri, 384) }
        EditedThumbnails.load(context, uri, 384, 1)?.let { value = it }
        missing = value == null
    }
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        thumb?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (missing) MissingPhoto(Modifier.align(Alignment.Center))
        RatingBadge(rating, Modifier.align(Alignment.TopEnd).padding(4.dp), flag, label)
    }
}

/** In place of a photo that cannot be shown, so its tile is not taken for one still loading. */
@Composable
private fun MissingPhoto(modifier: Modifier) {
    Icon(
        Icons.Outlined.ImageNotSupported,
        contentDescription = stringResource(R.string.photo_not_shown),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** One version of a recent photo; [count] is how many the photo has. */
private data class HomeEntry(val uri: Uri, val version: RecipeVersion, val count: Int, val name: String, val edited: Boolean) {
    val key get() = "$uri#${version.id}"
}

/** A version of a photo with several: its own edit, and its name in a corner. */
@Composable
private fun VersionTile(
    entry: HomeEntry,
    rating: Int,
    flag: PhotoLibraryQuery.Flag,
    label: PhotoLibraryQuery.ColorLabel,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    var missing by remember(entry.uri, entry.version.id) { mutableStateOf(false) }
    val thumb: Bitmap? by produceState<Bitmap?>(null, entry.uri, entry.version.id) {
        value = EditedThumbnails.load(context, entry.uri, 384, entry.version.id)
            ?: withContext(Dispatchers.IO) { ImageLoader.thumbnail(context, entry.uri, 384) }
        missing = value == null
    }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        thumb?.let {
            Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (missing) MissingPhoto(Modifier.align(Alignment.Center))
        VersionBadge(entry.version, Modifier.align(Alignment.BottomStart).padding(4.dp))
        RatingBadge(rating, Modifier.align(Alignment.TopEnd).padding(4.dp), flag, label)
    }
}

@Composable
private fun VersionBadge(version: RecipeVersion, modifier: Modifier = Modifier) {
    Text(
        versionLabel(version),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
private fun CompareHeader() {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (label in listOf(R.string.home_original, R.string.home_edited)) {
            Text(
                stringResource(label),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** The original and the edited photo side by side, whole, so the change is easy to judge. */
@Composable
private fun CompareRow(entry: HomeEntry, rating: Int, label: PhotoLibraryQuery.ColorLabel, onClick: () -> Unit) {
    val context = LocalContext.current
    val uri = entry.uri
    val original: Bitmap? by produceState<Bitmap?>(null, uri) {
        value = withContext(Dispatchers.IO) { ImageLoader.thumbnail(context, uri, COMPARE_SIZE) }
    }
    // (rendered, bitmap): the right side stays empty until the render is done.
    val edited by produceState<Pair<Boolean, Bitmap?>>(false to null, uri, entry.version.id) {
        value = true to EditedThumbnails.load(context, uri, COMPARE_SIZE, entry.version.id)
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick),
    ) {
        // Without a recipe the photo is unchanged, so both sides show the original.
        val previews = listOf(original, if (edited.first) edited.second ?: original else null)
        for ((index, bitmap) in previews.withIndex()) {
            Box(
                Modifier
                    .weight(1f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                bitmap?.let {
                    Image(
                        bitmap = it.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (index == 1) RatingBadge(rating, Modifier.align(Alignment.TopEnd).padding(4.dp), label = label)
                if (entry.count > 1 && bitmap != null && bitmap !== original) {
                    VersionBadge(entry.version, Modifier.align(Alignment.BottomStart).padding(4.dp))
                }
            }
        }
    }
}

private const val COMPARE_SIZE = 512

@Composable
private fun LibrarySortFilter(value: PhotoLibraryQuery.Sort, onSelect: (PhotoLibraryQuery.Sort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun label(sort: PhotoLibraryQuery.Sort) = when (sort) {
        PhotoLibraryQuery.Sort.RECENT -> R.string.library_sort_recent
        PhotoLibraryQuery.Sort.NAME -> R.string.library_sort_name
        PhotoLibraryQuery.Sort.RATING -> R.string.library_sort_rating
    }
    Box {
        FilterChip(value != PhotoLibraryQuery.Sort.RECENT, { open = true }, label = { Text(stringResource(label(value))) })
        DropdownMenu(open, { open = false }) {
            PhotoLibraryQuery.Sort.entries.forEach { sort ->
                DropdownMenuItem(text = { Text(stringResource(label(sort))) }, onClick = { onSelect(sort); open = false })
            }
        }
    }
}

@Composable
private fun LibraryFlagFilter(value: PhotoLibraryQuery.FlagFilter, onSelect: (PhotoLibraryQuery.FlagFilter) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun label(filter: PhotoLibraryQuery.FlagFilter) = when (filter) {
        PhotoLibraryQuery.FlagFilter.ALL -> R.string.library_flag_all
        PhotoLibraryQuery.FlagFilter.PICKED -> R.string.library_flag_picked
        PhotoLibraryQuery.FlagFilter.UNFLAGGED -> R.string.library_flag_unflagged
        PhotoLibraryQuery.FlagFilter.REJECTED -> R.string.library_flag_rejected
    }
    Box {
        FilterChip(
            value != PhotoLibraryQuery.FlagFilter.ALL, { open = true },
            label = { Text(stringResource(label(value))) },
            leadingIcon = { Icon(Icons.Outlined.Flag, contentDescription = null, Modifier.size(18.dp)) },
        )
        DropdownMenu(open, { open = false }) {
            PhotoLibraryQuery.FlagFilter.entries.forEach { filter ->
                DropdownMenuItem(text = { Text(stringResource(label(filter))) }, onClick = { onSelect(filter); open = false })
            }
        }
    }
}

/**
 * Lightroom's label filter: any number of colors, plus photos without a label. A photo shows
 * when its label is one of those ticked; with none ticked every photo shows.
 */
@Composable
private fun LibraryLabelFilter(value: PhotoLibraryQuery.LabelFilter, onChange: (PhotoLibraryQuery.LabelFilter) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val chosen = PhotoLibraryQuery.ColorLabel.entries.filter { it in value }
    Box {
        FilterChip(
            !value.isAll, { open = true },
            label = {
                Text(
                    when (chosen.size) {
                        0 -> stringResource(R.string.library_label_all)
                        1 -> stringResource(colorLabelName(chosen[0]))
                        else -> pluralStringResource(R.plurals.library_label_count, chosen.size, chosen.size)
                    },
                )
            },
            leadingIcon = {
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    val dots = chosen.filter { it != PhotoLibraryQuery.ColorLabel.NONE }
                    if (dots.isEmpty()) {
                        Icon(Icons.AutoMirrored.Outlined.Label, contentDescription = null, Modifier.size(18.dp))
                    } else {
                        dots.take(3).forEach { ColorLabelDot(it, 12.dp) }
                    }
                }
            },
        )
        DropdownMenu(open, { open = false }) {
            // The menu stays open, so several colors can be ticked in one go.
            for (label in PhotoLibraryQuery.ColorLabel.entries.drop(1) + PhotoLibraryQuery.ColorLabel.NONE) {
                DropdownMenuItem(
                    text = { Text(stringResource(if (label == PhotoLibraryQuery.ColorLabel.NONE) R.string.library_label_none else colorLabelName(label))) },
                    leadingIcon = { Checkbox(checked = label in value, onCheckedChange = null) },
                    trailingIcon = { if (label != PhotoLibraryQuery.ColorLabel.NONE) ColorLabelDot(label, 14.dp) },
                    onClick = { onChange(value.toggled(label)) },
                )
            }
            if (!value.isAll) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_label_all)) },
                    onClick = { onChange(PhotoLibraryQuery.LabelFilter.ALL); open = false },
                )
            }
        }
    }
}

@Composable
private fun LibraryStatusFilter(value: PhotoLibraryQuery.Status, onSelect: (PhotoLibraryQuery.Status) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun label(status: PhotoLibraryQuery.Status) = when (status) {
        PhotoLibraryQuery.Status.ALL -> R.string.library_status_all
        PhotoLibraryQuery.Status.EDITED -> R.string.library_status_edited
        PhotoLibraryQuery.Status.UNEDITED -> R.string.library_status_unedited
    }
    Box {
        FilterChip(value != PhotoLibraryQuery.Status.ALL, { open = true }, label = { Text(stringResource(label(value))) })
        DropdownMenu(open, { open = false }) {
            PhotoLibraryQuery.Status.entries.forEach { status ->
                DropdownMenuItem(text = { Text(stringResource(label(status))) }, onClick = { onSelect(status); open = false })
            }
        }
    }
}

/** The recent edits, then each album, then a chip that makes a new album. */
@Composable
private fun AlbumRow(albums: List<Album>, selected: String?, onSelect: (String?) -> Unit, onCreate: (String) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScrollWithHint(rememberScrollState()).padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(selected = selected == null, onClick = { onSelect(null) }, label = { Text(stringResource(R.string.recent_edits)) })
        for (album in albums) {
            FilterChip(
                selected = selected == album.id,
                onClick = { onSelect(album.id) },
                label = { Text(album.name) },
                leadingIcon = { Icon(Icons.Outlined.PhotoAlbum, contentDescription = null, Modifier.size(18.dp)) },
            )
        }
        AssistChip(
            onClick = { naming = true },
            label = { Text(stringResource(R.string.album_new)) },
            leadingIcon = { Icon(Icons.Outlined.Add, contentDescription = null, Modifier.size(18.dp)) },
        )
    }
    if (naming) {
        AlbumNameDialog(initial = "", onDismiss = { naming = false }) { name ->
            naming = false
            onCreate(name)
        }
    }
}

/** Renaming or deleting the album shown. */
@Composable
private fun AlbumMenu(album: Album, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val store = remember { CatalogStore.get(context) }
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.album_options)) }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.album_rename)) }, onClick = { menu = false; renaming = true })
            DropdownMenuItem(text = { Text(stringResource(R.string.album_delete)) }, onClick = { menu = false; deleting = true })
        }
    }
    if (renaming) {
        AlbumNameDialog(initial = album.name, onDismiss = { renaming = false }) { name ->
            renaming = false
            store.renameAlbum(album.id, name)
        }
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.album_delete_title, album.name)) },
            text = { Text(stringResource(R.string.album_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    onDeleted()
                    store.deleteAlbum(album.id)
                }) { Text(stringResource(R.string.album_delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
}

@Composable
private fun AlbumNameDialog(initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (initial.isEmpty()) R.string.album_new else R.string.album_rename)) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text(stringResource(R.string.album_name)) })
        },
        confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onDone(name) }) { Text(stringResource(android.R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.look_cancel)) } },
    )
}
