// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.map

import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.data.BasemapTiles
import io.github.steve_linux.photograin.data.MapLayer
import io.github.steve_linux.photograin.data.OsmTiles
import io.github.steve_linux.photograin.model.MapPlace
import io.github.steve_linux.photograin.model.MapViewport
import io.github.steve_linux.photograin.model.PhotoCluster
import io.github.steve_linux.photograin.model.PhotoClusters
import io.github.steve_linux.photograin.model.PlacedPhoto
import io.github.steve_linux.photograin.model.TileKey
import io.github.steve_linux.photograin.ui.home.DeviceThumbnails
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

/** What the map shows and where; the buttons around it move it through [animateTo]. */
@Stable
internal class PhotoMapState {
    var viewport by mutableStateOf<MapViewport?>(null)
    /** Set once the map has been framed on the photos, so new photos do not move it again. */
    var framed by mutableStateOf(false)
    private var animation: Job? = null

    fun stopAnimation() {
        animation?.cancel()
        animation = null
    }

    /** Glides to [target], zooming out and in on the way like a map app does, in about a third of a second. */
    fun animateTo(scope: kotlinx.coroutines.CoroutineScope, target: MapViewport) {
        val start = viewport ?: run {
            viewport = target
            return
        }
        stopAnimation()
        animation = scope.launch {
            var dx = target.centerX - start.centerX
            if (dx > 0.5) dx -= 1.0 else if (dx < -0.5) dx += 1.0
            val progress = Animatable(0f)
            progress.animateTo(1f, tween(350)) {
                val t = value.toDouble()
                viewport = start.copy(
                    centerX = MapViewport.wrap(start.centerX + dx * t),
                    centerY = start.centerY + (target.centerY - start.centerY) * t,
                    zoom = start.zoom + (target.zoom - start.zoom) * t,
                    width = target.width,
                    height = target.height,
                )
            }
        }
    }
}

/** Colours of the offline map, from the theme: quiet, so the photos stand out. */
internal data class MapColors(val water: Color, val land: Color, val border: Color, val label: Color, val halo: Color, val accent: Color)

/**
 * A slippy map of [photos], drawn with Compose: tiles of [layer] underneath, photos grouped into
 * markers that show their newest photo and how many there are. Drag to move, pinch or double
 * tap to zoom, tap a marker to pick it ([onSelect]); tapping elsewhere clears the choice.
 */
@Composable
internal fun PhotoMap(
    state: PhotoMapState,
    photos: List<PlacedPhoto>,
    layer: MapLayer,
    colors: MapColors,
    selected: PhotoCluster?,
    onSelect: (PhotoCluster?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val tilePx = with(density) { 256.dp.toPx() }.toDouble()
    val markerPx = with(density) { 52.dp.toPx() }
    val clusterRadius = with(density) { 60.dp.toPx() }.toDouble()
    val textMeasurer = rememberTextMeasurer(cacheSize = 256)
    val osmStatus by OsmTiles.status.collectAsStateWithLifecycle()

    // Tiles drawn or downloaded so far; [loaded] changes when one arrives, which redraws the map.
    val tiles = remember { TileMemory() }
    var loaded by remember { mutableIntStateOf(0) }
    val jobs = remember { HashMap<String, Job>() }
    val renderSlots = remember { Semaphore(2) }
    val palette = remember(colors) { BasemapTiles.Palette(colors.water.toArgb(), colors.land.toArgb(), colors.border.toArgb()) }
    LaunchedEffect(palette) {
        tiles.clearOffline()
        loaded++
    }

    val viewport = state.viewport
    // Groups change only when the zoom changes by a quarter step, not on every frame of a pinch.
    val zoomStep = viewport?.let { floor(it.zoom * 4) / 4 } ?: 0.0
    val clusters = remember(photos, zoomStep, tilePx) {
        PhotoClusters.cluster(photos, tilePx * 2.0.pow(zoomStep), clusterRadius)
    }

    // The thumbnails of the markers in view, loaded as they come into view.
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    val online = layer == MapLayer.OSM
    val useOffline = !online || osmStatus != OsmTiles.Status.OK

    // Which tiles the view needs; loads start for the missing ones and stop for those left behind.
    val tileZoom = viewport?.tileZoom(if (online) OsmTiles.MAX_ZOOM else MAX_OFFLINE_ZOOM) ?: 0
    val needed: List<Pair<String, TileKey>> = remember(viewport?.let { visibleKey(it, tileZoom) }, online, useOffline) {
        val vp = viewport ?: return@remember emptyList()
        val keys = vp.visibleTiles(tileZoom).map { it.key }.distinct()
        buildList {
            if (online) keys.forEach { add(TileMemory.osm(it) to it) }
            if (useOffline) keys.forEach { add(TileMemory.offline(it) to it) }
        }
    }
    LaunchedEffect(needed) {
        val wanted = needed.map { it.first }.toSet()
        jobs.entries.removeAll { (key, job) ->
            (key !in wanted).also { if (it) job.cancel() }
        }
        for ((name, key) in needed) {
            if (tiles.get(name) != null || jobs.containsKey(name)) continue
            jobs[name] = scope.launch {
                val bitmap: Bitmap? = if (name.startsWith("osm")) {
                    OsmTiles.load(context, key)
                } else {
                    renderSlots.withPermit { withContext(Dispatchers.Default) { BasemapTiles.render(context, key, palette) } }
                }
                if (bitmap != null) {
                    tiles.put(name, bitmap.asImageBitmap())
                    loaded++
                }
                jobs.remove(name)
            }
        }
    }

    // Covers of the markers in view, at most a screenful, newest first.
    val visibleCovers = remember(clusters, viewport) {
        val vp = viewport ?: return@remember emptyList()
        clusters.asSequence().filter { c ->
            val p = screenOf(vp, c.x, c.y)
            p.x > -markerPx && p.x < vp.width + markerPx && p.y > -markerPx && p.y < vp.height + markerPx
        }.map { it.cover.uri }.take(MAX_THUMBS).toList()
    }
    LaunchedEffect(visibleCovers) {
        for (uri in visibleCovers) {
            if (thumbs.containsKey(uri)) continue
            val bitmap = withContext(Dispatchers.IO) { DeviceThumbnails.load(context, Uri.parse(uri)) }
            if (bitmap != null) thumbs[uri] = bitmap.asImageBitmap()
        }
    }

    val currentClusters by rememberUpdatedState(clusters)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val places = remember(useOffline) {
        if (useOffline) runCatching { BasemapTiles.basemap(context).places }.getOrDefault(emptyList()) else emptyList()
    }

    Canvas(
        modifier
            .onSizeChanged { size ->
                val vp = state.viewport
                state.viewport = vp?.copy(width = size.width, height = size.height)
                    ?: MapViewport(0.5, 0.42, 1.0, size.width, size.height, tilePx)
            }
            .pointerInput(Unit) {
                detectTransformGestures { centroid, pan, zoom, _ ->
                    state.stopAnimation()
                    val vp = state.viewport ?: return@detectTransformGestures
                    state.viewport = vp.zoomBy(zoom.toDouble(), centroid.x.toDouble(), centroid.y.toDouble())
                        .panBy(pan.x.toDouble(), pan.y.toDouble())
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = { at ->
                        val vp = state.viewport ?: return@detectTapGestures
                        state.animateTo(scope, vp.zoomBy(2.0, at.x.toDouble(), at.y.toDouble()))
                    },
                    onTap = { at ->
                        val vp = state.viewport ?: return@detectTapGestures
                        val hit = currentClusters.lastOrNull { c ->
                            val p = screenOf(vp, c.x, c.y)
                            abs(p.x - at.x) <= markerPx / 2 + 8 && p.y - at.y in -8f..(markerPx + 16)
                        }
                        currentOnSelect(hit)
                    },
                )
            },
    ) {
        // Read here so that a tile arriving redraws the map.
        if (loaded < 0) return@Canvas
        val vp = viewport ?: return@Canvas
        drawRect(colors.water)
        drawTiles(vp, tileZoom, tiles, online, useOffline, colors)
        if (useOffline) drawPlaces(vp, places, colors, textMeasurer)
        drawMarkers(vp, clusters, selected, thumbs, markerPx, colors, textMeasurer)
    }
}

/** Changes when the set of tiles in view changes, not on every small pan. */
private fun visibleKey(vp: MapViewport, z: Int): String {
    val n = 1 shl z
    return "$z/${floor(vp.worldX(0.0) * n).toInt()}/${floor(vp.worldX(vp.width.toDouble()) * n).toInt()}/" +
        "${floor(vp.worldY(0.0) * n).toInt()}/${floor(vp.worldY(vp.height.toDouble()) * n).toInt()}"
}

/** Where Mercator [x], [y] is on screen, taking the copy of the world nearest the middle of the view. */
private fun screenOf(vp: MapViewport, x: Double, y: Double): Offset {
    var dx = x - vp.centerX
    if (dx > 0.5) dx -= 1.0 else if (dx < -0.5) dx += 1.0
    return Offset((dx * vp.worldSize + vp.width / 2.0).toFloat(), vp.screenY(y).toFloat())
}

private fun DrawScope.drawTiles(
    vp: MapViewport,
    z: Int,
    tiles: TileMemory,
    online: Boolean,
    useOffline: Boolean,
    colors: MapColors,
) {
    val n = 1 shl z
    val size = vp.worldSize / n
    for (t in vp.visibleTiles(z)) {
        val left = vp.screenX(t.column.toDouble() / n)
        val top = vp.screenY(t.row.toDouble() / n)
        val dst = IntOffset(floor(left).toInt(), floor(top).toInt())
        val dstSize = IntSize((floor(left + size) - floor(left)).toInt(), (floor(top + size) - floor(top)).toInt())
        // The tile itself, else the nearest larger one already there, enlarged, else plain land.
        val order = buildList {
            if (online) add(TileMemory::osm)
            if (useOffline) add(TileMemory::offline)
        }
        var drawn = false
        for (name in order) {
            var key: TileKey? = t.key
            var depth = 0
            while (key != null && depth <= 4 && !drawn) {
                val image = tiles.get(name(key))
                if (image != null) {
                    val part = 1 shl depth
                    val sub = image.width / part
                    val sx = (t.key.x % part) * sub
                    val sy = (t.key.y % part) * sub
                    drawImage(image, IntOffset(sx, sy), IntSize(sub, sub), dst, dstSize, filterQuality = FilterQuality.Low)
                    drawn = true
                }
                key = key.parent()
                depth++
            }
            if (drawn) break
        }
        if (!drawn && !useOffline) drawRect(colors.land, Offset(dst.x.toFloat(), dst.y.toFloat()), Size(dstSize.width.toFloat(), dstSize.height.toFloat()))
    }
}

/** City names of the offline map: the most important first, none overlapping, a screenful at most. */
private fun DrawScope.drawPlaces(
    vp: MapViewport,
    places: List<MapPlace>,
    colors: MapColors,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    val style = TextStyle(
        color = colors.label,
        fontSize = 12.sp,
        shadow = Shadow(colors.halo, Offset.Zero, 6f),
    )
    val taken = ArrayList<Rect>()
    val dot = 2.5.dp.toPx()
    for (place in places) {
        if (place.minZoom > vp.zoom + 1.5) continue
        val p = screenOf(vp, place.x, place.y)
        if (p.x < -100 || p.x > vp.width + 100 || p.y < -20 || p.y > vp.height + 20) continue
        val layout = measurer.measure(place.name, style)
        val box = Rect(p.x - dot, p.y - layout.size.height / 2f, p.x + dot + 4 + layout.size.width, p.y + layout.size.height / 2f)
        if (taken.any { it.overlaps(box.inflate(4f)) }) continue
        taken += box
        drawCircle(colors.label, dot, p)
        drawText(layout, topLeft = Offset(p.x + dot + 4, p.y - layout.size.height / 2f))
        if (taken.size >= MAX_LABELS) break
    }
}

/** A marker is the newest photo of its group in a white frame with a point below, and a count when it holds several. */
private fun DrawScope.drawMarkers(
    vp: MapViewport,
    clusters: List<PhotoCluster>,
    selected: PhotoCluster?,
    thumbs: Map<String, ImageBitmap>,
    markerPx: Float,
    colors: MapColors,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    val frame = 2.dp.toPx()
    val radius = 8.dp.toPx()
    val pointer = 7.dp.toPx()
    val badgeStyle = TextStyle(color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    val selectedUris = selected?.photos?.map { it.uri }?.toSet().orEmpty()
    // The selected group is drawn last, on top.
    val ordered = clusters.sortedBy { c -> if (c.photos.any { it.uri in selectedUris }) 1 else 0 }
    for (c in ordered) {
        val p = screenOf(vp, c.x, c.y)
        if (p.x < -markerPx || p.x > vp.width + markerPx || p.y < -16 || p.y > vp.height + markerPx + pointer) continue
        val isSelected = c.photos.any { it.uri in selectedUris }
        val edge = if (isSelected) colors.accent else Color.White
        // The point of the marker is the place: the photo sits just above it.
        val left = p.x - markerPx / 2
        val top = p.y - pointer - markerPx
        val tip = Path().apply {
            moveTo(p.x - pointer, top + markerPx - 1)
            lineTo(p.x + pointer, top + markerPx - 1)
            lineTo(p.x, p.y)
            close()
        }
        drawRoundRect(Color.Black.copy(alpha = 0.35f), Offset(left + 1, top + 2), Size(markerPx, markerPx), CornerRadius(radius))
        drawPath(tip, edge)
        drawRoundRect(edge, Offset(left, top), Size(markerPx, markerPx), CornerRadius(radius))
        val inner = Rect(left + frame, top + frame, left + markerPx - frame, top + markerPx - frame)
        val image = thumbs[c.cover.uri]
        val clip = Path().apply { addRoundRect(RoundRect(inner, CornerRadius(radius - frame))) }
        clipPath(clip) {
            if (image != null) {
                val side = minOf(image.width, image.height)
                drawImage(
                    image,
                    IntOffset((image.width - side) / 2, (image.height - side) / 2),
                    IntSize(side, side),
                    IntOffset(inner.left.roundToInt(), inner.top.roundToInt()),
                    IntSize(inner.width.roundToInt(), inner.height.roundToInt()),
                    filterQuality = FilterQuality.Medium,
                )
            } else {
                drawRect(colors.land, inner.topLeft, inner.size)
            }
        }
        if (c.size > 1) {
            val text = if (c.size > 999) "999+" else c.size.toString()
            val layout = measurer.measure(text, badgeStyle)
            val h = layout.size.height + 2.dp.toPx()
            val w = maxOf(h, layout.size.width + 10.dp.toPx())
            val bx = left + markerPx - w / 2 - 2.dp.toPx()
            val by = top - h / 2 + 2.dp.toPx()
            drawRoundRect(colors.accent, Offset(bx, by), Size(w, h), CornerRadius(h / 2))
            drawRoundRect(Color.White, Offset(bx, by), Size(w, h), CornerRadius(h / 2), style = Stroke(1.5f))
            drawText(layout, topLeft = Offset(bx + (w - layout.size.width) / 2, by + (h - layout.size.height) / 2))
        }
    }
}

/**
 * Tiles kept in memory while the map is open: offline ones (redrawn when the theme changes)
 * and downloaded ones, by their name, within an eighth of the app's memory.
 */
internal class TileMemory {
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 8).toInt()) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun get(name: String): ImageBitmap? = cache.get(name)
    fun put(name: String, image: ImageBitmap) {
        cache.put(name, image)
    }

    fun clearOffline() {
        cache.snapshot().keys.filter { it.startsWith("off") }.forEach { cache.remove(it) }
    }

    companion object {
        fun osm(key: TileKey) = "osm/${key.z}/${key.x}/${key.y}"
        fun offline(key: TileKey) = "off/${key.z}/${key.x}/${key.y}"
    }
}

/** Kilometres per Mercator unit at latitude [lat] (degrees), to say "near" a place sensibly anywhere. */
internal fun kmPerMercatorUnit(lat: Double): Double = 40_075.0 * cos(Math.toRadians(lat))


/** Past this the offline map has no more detail to show; markers still separate up to street level. */
private const val MAX_OFFLINE_ZOOM = 12
private const val MAX_THUMBS = 80
private const val MAX_LABELS = 60

