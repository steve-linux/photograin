// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import io.github.steve_linux.photograin.model.Basemap
import io.github.steve_linux.photograin.model.MapShape
import io.github.steve_linux.photograin.model.PolygonClip
import io.github.steve_linux.photograin.model.TileKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Where the map's tiles come from. */
enum class MapLayer {
    /** Drawn on the phone from the world map inside the app: coasts, lakes, borders. No connection. */
    OFFLINE,

    /** OpenStreetMap's standard tiles, downloaded from tile.openstreetmap.org when the person turns them on. */
    OSM,
}

/** The Map tab's own choices, apart from the app settings: kept even if the map is never opened again. */
class MapPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("map", Context.MODE_PRIVATE)

    /** The online layer is never chosen by default: only after the person has read what it sends. */
    var layer: MapLayer
        get() = if (prefs.getString(KEY_LAYER, null) == MapLayer.OSM.name) MapLayer.OSM else MapLayer.OFFLINE
        set(value) = prefs.edit().putString(KEY_LAYER, value.name).apply()

    private companion object {
        const val KEY_LAYER = "layer"
    }
}

/** The offline world map, drawn into tiles like those of a map server. */
object BasemapTiles {
    /** Offline tiles are drawn at this size: sharp on phone screens, cheap to draw. */
    const val SIZE = 512

    /** Coast, lakes and borders: the colours follow the app's light or dark theme. */
    data class Palette(val water: Int, val land: Int, val border: Int)

    @Volatile private var basemap: Basemap? = null

    fun basemap(context: Context): Basemap = basemap ?: synchronized(this) {
        basemap ?: context.assets.open("basemap/world.pgmap").bufferedReader().use(Basemap::read).also { basemap = it }
    }

    fun render(context: Context, key: TileKey, palette: Palette): Bitmap {
        val map = basemap(context)
        val detail = map.detailFor(key.z.toDouble())
        val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.RGB_565)
        val canvas = Canvas(bitmap)
        canvas.drawColor(palette.water)
        val n = (1 shl key.z).toFloat()
        val scale = SIZE * n
        val x0 = key.x / n
        val y0 = key.y / n
        val x1 = (key.x + 1) / n
        val y1 = (key.y + 1) / n
        // A small margin, so a coast drawn on the edge of two tiles joins without a seam.
        val m = 2f / scale
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        fun drawPolygons(shapes: List<MapShape>, color: Int) {
            fill.color = color
            val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
            for (shape in shapes) {
                if (!shape.intersects(x0 - m, y0 - m, x1 + m, y1 + m)) continue
                path.rewind()
                for (ring in shape.rings) {
                    val cut = PolygonClip.clip(ring, x0 - m, y0 - m, x1 + m, y1 + m)
                    if (cut.isEmpty()) continue
                    path.moveTo((cut[0] - x0) * scale, (cut[1] - y0) * scale)
                    var i = 2
                    while (i < cut.size) {
                        path.lineTo((cut[i] - x0) * scale, (cut[i + 1] - y0) * scale)
                        i += 2
                    }
                    path.close()
                }
                canvas.drawPath(path, fill)
            }
        }
        drawPolygons(map.land[detail], palette.land)
        drawPolygons(map.lakes[detail], palette.water)
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = palette.border
            strokeWidth = if (key.z < 4) 1.5f else 2f
            strokeJoin = Paint.Join.ROUND
        }
        for (shape in map.borders[detail]) {
            if (!shape.intersects(x0 - m, y0 - m, x1 + m, y1 + m)) continue
            val line = shape.rings[0]
            var i = 2
            while (i < line.size) {
                val ax = line[i - 2]; val ay = line[i - 1]
                val bx = line[i]; val by = line[i + 1]
                // Only the segments that cross this tile: far points would not fit a float canvas well.
                if (maxOf(ax, bx) >= x0 - m && minOf(ax, bx) <= x1 + m && maxOf(ay, by) >= y0 - m && minOf(ay, by) <= y1 + m) {
                    canvas.drawLine((ax - x0) * scale, (ay - y0) * scale, (bx - x0) * scale, (by - y0) * scale, stroke)
                }
                i += 2
            }
        }
        return bitmap
    }
}

/**
 * OpenStreetMap's standard tiles, fetched as its tile usage policy asks
 * (https://operations.osmfoundation.org/policies/tiles/): an app-specific User-Agent, at most
 * two connections, tiles kept on the phone for at least a week and revalidated rather than
 * downloaded again, only the tiles in view (never prefetched or downloaded in bulk), up to zoom 19,
 * and the "© OpenStreetMap contributors" credit always on screen.
 */
object OsmTiles {
    const val SIZE = 256
    const val MAX_ZOOM = 19
    const val ATTRIBUTION_URL = "https://www.openstreetmap.org/copyright"
    private const val URL_TEMPLATE = "https://tile.openstreetmap.org/%d/%d/%d.png"
    private const val MIN_CACHE_MILLIS = 7L * 24 * 60 * 60 * 1000
    private const val CACHE_BYTES = 100L * 1024 * 1024

    enum class Status { OK, OFFLINE, REFUSED }

    private val _status = MutableStateFlow(Status.OK)

    /** OFFLINE after a failed download, REFUSED when the server said no (then nothing more is asked this session). */
    val status: StateFlow<Status> = _status.asStateFlow()

    private val connections = Semaphore(2)
    @Volatile private var trimmed = false

    /** The tile from the phone's cache when fresh, else from the server; the stale copy if the server cannot be reached. */
    suspend fun load(context: Context, key: TileKey): Bitmap? = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "osm-tiles/${key.z}/${key.x}")
        val file = File(dir, "${key.y}.png")
        val meta = File(dir, "${key.y}.meta")
        val cached = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
        val info = readMeta(meta)
        if (cached != null && info != null && info.expires > System.currentTimeMillis()) {
            // Marks it as recently used, so trimming the cache drops other tiles first.
            file.setLastModified(System.currentTimeMillis())
            return@withContext cached
        }
        if (_status.value == Status.REFUSED) return@withContext cached
        trimOnce(context)
        connections.withPermit {
            try {
                val conn = URL(URL_TEMPLATE.format(Locale.ROOT, key.z, key.x, key.y)).openConnection() as HttpURLConnection
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", userAgent(context))
                if (cached != null && info != null) {
                    info.etag?.let { conn.setRequestProperty("If-None-Match", it) }
                    info.lastModified?.let { conn.setRequestProperty("If-Modified-Since", it) }
                }
                try {
                    when (val code = conn.responseCode) {
                        HttpURLConnection.HTTP_OK -> {
                            val bytes = conn.inputStream.use { it.readBytes() }
                            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@withPermit cached
                            dir.mkdirs()
                            file.writeBytes(bytes)
                            writeMeta(meta, conn)
                            _status.value = Status.OK
                            bitmap
                        }
                        HttpURLConnection.HTTP_NOT_MODIFIED -> {
                            writeMeta(meta, conn, info)
                            _status.value = Status.OK
                            cached
                        }
                        403, 418, 429 -> {
                            // Blocked or asked to slow down: stop asking until the app is opened again.
                            Log.w("OsmTiles", "Tile server answered $code")
                            _status.value = Status.REFUSED
                            cached
                        }
                        else -> cached
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: IOException) {
                if (_status.value != Status.REFUSED) _status.value = Status.OFFLINE
                cached
            }
        }
    }

    /** Lets the map try again after the connection came back. */
    fun retry() {
        if (_status.value == Status.OFFLINE) _status.value = Status.OK
    }

    fun clearCache(context: Context) {
        File(context.cacheDir, "osm-tiles").deleteRecursively()
    }

    fun cacheBytes(context: Context): Long =
        File(context.cacheDir, "osm-tiles").walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private class Meta(val expires: Long, val etag: String?, val lastModified: String?)

    private fun readMeta(file: File): Meta? = runCatching {
        if (!file.exists()) return null
        val lines = file.readLines()
        Meta(lines[0].toLong(), lines.getOrNull(1)?.ifBlank { null }, lines.getOrNull(2)?.ifBlank { null })
    }.getOrNull()

    /** The tile's expiry: what the server says, but never less than a week. */
    private fun writeMeta(file: File, conn: HttpURLConnection, previous: Meta? = null) {
        val now = System.currentTimeMillis()
        val maxAge = conn.getHeaderField("Cache-Control")
            ?.let { Regex("max-age=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            ?.times(1000)
        val expiresHeader = conn.getHeaderFieldDate("Expires", 0L).takeIf { it > 0 }?.minus(now)
        val lifetime = maxOf(MIN_CACHE_MILLIS, maxAge ?: expiresHeader ?: 0L)
        val etag = conn.getHeaderField("ETag") ?: previous?.etag
        val lastModified = conn.getHeaderField("Last-Modified") ?: previous?.lastModified
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText("${now + lifetime}\n${etag.orEmpty()}\n${lastModified.orEmpty()}\n")
        }
    }

    /** Keeps the cache under [CACHE_BYTES], dropping the tiles looked at least recently. */
    private fun trimOnce(context: Context) {
        if (trimmed) return
        trimmed = true
        runCatching {
            val files = File(context.cacheDir, "osm-tiles").walkTopDown().filter { it.isFile && it.name.endsWith(".png") }
                .sortedByDescending { it.lastModified() }.toList()
            var total = 0L
            for (f in files) {
                total += f.length()
                if (total > CACHE_BYTES) {
                    f.delete()
                    File(f.path.removeSuffix(".png") + ".meta").delete()
                }
            }
        }
    }

    @Volatile private var agent: String? = null

    /** "Photograin/0.3.0 (+https://github.com/steve-linux/photograin)": the app and where to find it, nothing about the person. */
    private fun userAgent(context: Context): String = agent ?: run {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "dev"
        "Photograin/$version (+https://github.com/steve-linux/photograin)".also { agent = it }
    }
}
