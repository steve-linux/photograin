// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.map

import android.Manifest
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOutMap
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.BasemapTiles
import io.github.steve_linux.photograin.data.DevicePhotos
import io.github.steve_linux.photograin.data.MapLayer
import io.github.steve_linux.photograin.data.MapPreferences
import io.github.steve_linux.photograin.data.OsmTiles
import io.github.steve_linux.photograin.data.PhotoLocations
import io.github.steve_linux.photograin.model.MapViewport
import io.github.steve_linux.photograin.model.Mercator
import io.github.steve_linux.photograin.model.PhotoCluster
import io.github.steve_linux.photograin.model.PlacedPhoto
import io.github.steve_linux.photograin.ui.components.HintedLazyRow
import io.github.steve_linux.photograin.ui.home.DeviceThumbnail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The photos on a map, by where they were taken (EXIF GPS), as Lightroom's Map view: the
 * phone's photos when access was given, and those edited in Photograin. The map works offline;
 * OpenStreetMap's detailed map is a choice the person makes, after reading what it sends.
 */
@Composable
internal fun MapTab(modifier: Modifier, recents: List<Uri>, onOpen: (Uri) -> Unit) {
    val context = LocalContext.current
    val prefs = remember { MapPreferences(context) }
    var layer by remember { mutableStateOf(prefs.layer) }
    var access by remember { mutableStateOf(DevicePhotos.access(context)) }
    var canLocate by remember { mutableStateOf(PhotoLocations.canReadLocations(context)) }
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        access = DevicePhotos.access(context)
        canLocate = PhotoLocations.canReadLocations(context)
        refresh++
        onPauseOrDispose { }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        access = DevicePhotos.access(context)
        canLocate = PhotoLocations.canReadLocations(context)
        refresh++
    }
    val gallery by produceState(emptyList<Pair<Uri, Long>>(), access, refresh) {
        value = if (access == DevicePhotos.Access.NONE) emptyList() else withContext(Dispatchers.IO) {
            DevicePhotos.query(context).map { Uri.parse(it.uri) to it.takenMillis }
        }
    }
    LaunchedEffect(gallery, recents, canLocate) {
        PhotoLocations.index(context, gallery + recents.map { it to 0L })
    }
    val entries by PhotoLocations.entries.collectAsStateWithLifecycle()
    val progress by PhotoLocations.progress.collectAsStateWithLifecycle()
    val wanted = remember(gallery, recents) { (gallery.map { it.first.toString() } + recents.map { it.toString() }).distinct() }
    val placed = remember(wanted, entries) {
        wanted.mapNotNull { uri ->
            val e = entries[uri] ?: return@mapNotNull null
            e.position?.let { PlacedPhoto(uri, Mercator.x(it.lon), Mercator.y(it.lat), e.takenMillis) }
        }
    }
    val withoutPosition = remember(wanted, entries) { wanted.count { entries[it]?.let { e -> e.position == null } == true } }

    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val colors = remember(dark) {
        if (dark) {
            MapColors(Color(0xFF16191D), Color(0xFF2E3136), Color(0xFF5C6168), Color(0xFFC9CDD2), Color(0xFF16191D), Color(0xFF4A8FE7))
        } else {
            MapColors(Color(0xFFBFD4E6), Color(0xFFF1EFEA), Color(0xFFA9A39A), Color(0xFF45474B), Color(0xFFF1EFEA), Color(0xFF1473E6))
        }
    }
    val state = remember { PhotoMapState() }
    val scope = rememberCoroutineScope()
    var selectedUris by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val selected = remember(selectedUris, placed) {
        val set = selectedUris.toSet()
        placed.filter { it.uri in set }.takeIf { it.isNotEmpty() }?.let { list ->
            PhotoCluster(list.map { it.x }.average(), list.map { it.y }.average(), list)
        }
    }
    var askOnline by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val markerPx = with(density) { 60.dp.toPx() }.toDouble()
    val buttonsPx = with(density) { 72.dp.toPx() }.toDouble()
    val panelPx = with(density) { 170.dp.toPx() }.toDouble()

    fun fit(photos: List<PlacedPhoto>, withPanel: Boolean = false) {
        val vp = state.viewport ?: return
        if (photos.isEmpty() || vp.width == 0) return
        state.animateTo(
            scope,
            MapViewport.fit(
                photos.map { it.x }.toDoubleArray(),
                photos.map { it.y }.toDoubleArray(),
                vp.width, vp.height, vp.tile, padding = markerPx, maxZoom = 14.0,
                // Clear of the buttons on the right, of the marker's photo above its point,
                // and of the photo strip when it is open.
                insetTop = markerPx * 1.2,
                insetRight = buttonsPx,
                insetBottom = if (withPanel) panelPx else 0.0,
            ),
        )
    }
    // Framed on the photos once they are known; after that the map stays where it was left.
    LaunchedEffect(placed.isNotEmpty(), state.viewport?.width) {
        if (!state.framed && placed.isNotEmpty() && (state.viewport?.width ?: 0) > 0) {
            state.framed = true
            fit(placed)
        }
    }

    Box(modifier) {
        PhotoMap(
            state = state,
            photos = placed,
            layer = layer,
            colors = colors,
            selected = selected,
            onSelect = { c -> selectedUris = c?.photos?.map { it.uri }.orEmpty() },
            modifier = Modifier.fillMaxSize(),
        )

        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (access == DevicePhotos.Access.NONE || !canLocate) {
                MapNotice(
                    text = stringResource(if (access == DevicePhotos.Access.NONE) R.string.map_access_photos else R.string.map_access_location),
                    action = stringResource(R.string.map_allow),
                    onAction = {
                        val asked = DevicePhotos.permissions.toMutableList()
                        if (Build.VERSION.SDK_INT >= 29) asked += Manifest.permission.ACCESS_MEDIA_LOCATION
                        request.launch(asked.toTypedArray())
                    },
                )
            }
            progress?.let { p ->
                MapNotice(text = stringResource(R.string.map_reading, p.done, p.total)) {
                    LinearProgressIndicator(
                        progress = { if (p.total == 0) 0f else p.done.toFloat() / p.total },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    )
                }
            }
            if (progress == null && placed.isEmpty() && wanted.isNotEmpty() && withoutPosition > 0) {
                MapNotice(text = stringResource(R.string.map_none_located))
            }
            OnlineStatus(layer)
        }

        // Layer, zoom and "all photos" on the right, within thumb reach.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LayerButton(layer) { chosen ->
                if (chosen == MapLayer.OSM && layer != MapLayer.OSM) {
                    askOnline = true
                } else {
                    layer = chosen
                    prefs.layer = chosen
                }
            }
            MapButton(Icons.Outlined.Add, R.string.map_zoom_in) {
                state.viewport?.let { state.animateTo(scope, it.zoomBy(2.0, it.width / 2.0, it.height / 2.0)) }
            }
            MapButton(Icons.Outlined.Remove, R.string.map_zoom_out) {
                state.viewport?.let { state.animateTo(scope, it.zoomBy(0.5, it.width / 2.0, it.height / 2.0)) }
            }
            if (placed.isNotEmpty()) MapButton(Icons.Outlined.ZoomOutMap, R.string.map_show_all) { fit(placed) }
        }

        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            Attribution(layer, Modifier.align(Alignment.Start).padding(start = 8.dp, bottom = 4.dp))
            selected?.let { cluster ->
                // Back closes the list first, as it would a sheet, instead of leaving the app.
                BackHandler { selectedUris = emptyList() }
                SelectionPanel(
                    cluster = cluster,
                    onOpen = { onOpen(Uri.parse(it)) },
                    onZoom = { fit(cluster.photos, withPanel = true) },
                    onClose = { selectedUris = emptyList() },
                )
            }
        }
    }

    if (askOnline) {
        AlertDialog(
            onDismissRequest = { askOnline = false },
            title = { Text(stringResource(R.string.map_online_title)) },
            text = { Text(stringResource(R.string.map_online_body)) },
            confirmButton = {
                TextButton(onClick = {
                    askOnline = false
                    OsmTiles.retry()
                    layer = MapLayer.OSM
                    prefs.layer = MapLayer.OSM
                }) { Text(stringResource(R.string.map_online_confirm)) }
            },
            dismissButton = { TextButton(onClick = { askOnline = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
}

@Composable
private fun MapNotice(text: String, action: String? = null, onAction: () -> Unit = {}, extra: @Composable () -> Unit = {}) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, tonalElevation = 2.dp, shadowElevation = 2.dp) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (action != null) TextButton(onClick = onAction) { Text(action) }
            }
            extra()
        }
    }
}

/** Says so when the detailed map cannot be loaded: the offline map shows meanwhile. */
@Composable
private fun OnlineStatus(layer: MapLayer) {
    if (layer != MapLayer.OSM) return
    val status by OsmTiles.status.collectAsStateWithLifecycle()
    if (status == OsmTiles.Status.OK) return
    MapNotice(
        text = stringResource(if (status == OsmTiles.Status.REFUSED) R.string.map_online_refused else R.string.map_online_unreachable),
        action = if (status == OsmTiles.Status.OFFLINE) stringResource(R.string.map_retry) else null,
        onAction = OsmTiles::retry,
    )
}

@Composable
private fun MapButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp) {
        IconButton(onClick = onClick) { Icon(icon, contentDescription = stringResource(label)) }
    }
}

@Composable
private fun LayerButton(layer: MapLayer, onChoose: (MapLayer) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        MapButton(Icons.Outlined.Layers, R.string.map_layers) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((value, label, icon) in listOf(
                Triple(MapLayer.OFFLINE, R.string.map_layer_offline, Icons.Outlined.CloudOff),
                Triple(MapLayer.OSM, R.string.map_layer_osm, Icons.Outlined.ZoomIn),
            )) {
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    leadingIcon = { RadioButton(selected = layer == value, onClick = null) },
                    trailingIcon = { Icon(icon, contentDescription = null) },
                    onClick = {
                        open = false
                        onChoose(value)
                    },
                )
            }
        }
    }
}

/** The map's credit, as its licence asks: OpenStreetMap's links to its copyright page. */
@Composable
private fun Attribution(layer: MapLayer, modifier: Modifier) {
    val uriHandler = LocalUriHandler.current
    val osm = layer == MapLayer.OSM
    Surface(
        modifier = modifier.clip(RoundedCornerShape(4.dp)).then(
            if (osm) Modifier.clickable { runCatching { uriHandler.openUri(OsmTiles.ATTRIBUTION_URL) } } else Modifier,
        ),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
    ) {
        Text(
            stringResource(if (osm) R.string.map_credit_osm else R.string.map_credit_offline),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

/** The photos of the chosen marker, with the nearest town when the offline map knows one. */
@Composable
private fun SelectionPanel(cluster: PhotoCluster, onOpen: (String) -> Unit, onZoom: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val place = remember(cluster.x, cluster.y) {
        val lat = Mercator.lat(cluster.y)
        // A town names the group only when the photos are all around it: the middle of Rome,
        // Milan and Palermo is somewhere none of them was taken.
        val b = cluster.bounds()
        val spreadKm = maxOf(b[2] - b[0], b[3] - b[1]) * kmPerMercatorUnit(lat)
        if (spreadKm > NEAR_KM) return@remember null
        runCatching {
            BasemapTiles.basemap(context).nearestPlace(cluster.x, cluster.y, NEAR_KM / kmPerMercatorUnit(lat))?.name
        }.getOrNull()
    }
    val photos = remember(cluster) { cluster.photos.sortedByDescending { it.takenMillis } }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(pluralStringResource(R.plurals.map_photos, cluster.size, cluster.size), style = MaterialTheme.typography.titleSmall)
                    place?.let {
                        Text(stringResource(R.string.map_near, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (cluster.size > 1) {
                    IconButton(onClick = onZoom) { Icon(Icons.Outlined.ZoomIn, contentDescription = stringResource(R.string.map_zoom_here)) }
                }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.close)) }
            }
            HintedLazyRow(
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(photos, key = { it.uri }) { p ->
                    DeviceThumbnail(
                        uri = Uri.parse(p.uri),
                        selected = false,
                        description = stringResource(R.string.map_open_photo),
                        modifier = Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)).clickable { onOpen(p.uri) },
                    )
                }
            }
        }
    }
}

private const val NEAR_KM = 40.0
