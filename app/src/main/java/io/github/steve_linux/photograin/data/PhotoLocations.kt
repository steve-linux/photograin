// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import io.github.steve_linux.photograin.model.LatLon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Where each photo was taken, read from its EXIF GPS data, for the Map tab. Reading is done once
 * per photo, in the background and offline, and kept in a small index in the app's private,
 * not backed up, storage; nothing about the positions ever leaves the phone.
 */
object PhotoLocations {
    /** A photo's position, or none when [position] is null, and when it was taken (0 if unknown). */
    data class Entry(val position: LatLon?, val takenMillis: Long)

    data class Progress(val done: Int, val total: Int)

    private val _entries = MutableStateFlow<Map<String, Entry>>(emptyMap())
    val entries: StateFlow<Map<String, Entry>> = _entries.asStateFlow()

    private val _progress = MutableStateFlow<Progress?>(null)
    val progress: StateFlow<Progress?> = _progress.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var loaded = false

    /**
     * Since Android 10 the system hides the GPS data of other apps' photos unless the app holds
     * this permission, which comes with access to the photos; before, it was always readable.
     */
    fun canReadLocations(context: Context): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Reads the positions of those of [photos] not read yet; each comes with its date when known (0 if not). */
    @Synchronized
    fun index(context: Context, photos: List<Pair<Uri, Long>>) {
        val app = context.applicationContext
        load(app)
        // Without the permission the positions would read as missing: better not to read them yet.
        if (!canReadLocations(app)) return
        val wanted = photos.distinctBy { it.first }.filter { it.first.toString() !in _entries.value }
        if (wanted.isEmpty()) return
        val previous = job
        job = scope.launch {
            previous?.join()
            val todo = wanted.filter { it.first.toString() !in _entries.value }
            val found = HashMap<String, Entry>()
            todo.forEachIndexed { i, (uri, taken) ->
                if (!isActive) return@launch
                _progress.value = Progress(i, todo.size)
                found[uri.toString()] = read(app, uri, taken)
                // Markers appear while the reading goes on, a batch at a time.
                if (found.size >= BATCH || i == todo.lastIndex) {
                    synchronized(this@PhotoLocations) {
                        // [clear] may just have been called: what it forgot does not come back.
                        if (!isActive) return@launch
                        _entries.value = _entries.value + found
                        save(app)
                    }
                    found.clear()
                }
            }
        }.also { it.invokeOnCompletion { finished() } }
    }

    @Synchronized
    private fun finished() {
        if (job?.isActive != true) _progress.value = null
    }

    /** Forgets every position read, for "read again" after a permission change or edits made elsewhere. */
    @Synchronized
    fun clear(context: Context) {
        // Every request, not only the last. The last stays in [job] for the next one to wait for.
        scope.coroutineContext.cancelChildren()
        _progress.value = null
        _entries.value = emptyMap()
        file(context.applicationContext).delete()
    }

    /**
     * Where [exif] says the photo was taken, or null. Zeros count as missing: some cameras write
     * them without a fix, and Android hands them out in place of a position the app may not read.
     */
    fun position(exif: ExifInterface): LatLon? = exif.latLong?.let { (lat, lon) -> LatLon(lat, lon) }
        ?.takeIf { !(it.lat == 0.0 && it.lon == 0.0) && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }

    private fun read(context: Context, uri: Uri, taken: Long): Entry {
        val exif = openExif(context, uri) ?: return Entry(null, taken)
        val position = position(exif)
        val date = if (taken > 0) taken else exifDate(exif)
        return Entry(position, date)
    }

    /** The EXIF of [uri], from the original with its GPS data when the system gives it. */
    fun openExif(context: Context, uri: Uri): ExifInterface? {
        val resolver = context.contentResolver
        // The original, with its GPS data, is only given for a MediaStore address.
        val original: Uri? = if (Build.VERSION.SDK_INT >= 29) {
            val media = if (uri.authority == MediaStore.AUTHORITY) uri else runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
            media?.let { MediaStore.setRequireOriginal(it) }
        } else {
            null
        }
        for (candidate in listOfNotNull(original, uri)) {
            val exif = runCatching { resolver.openInputStream(candidate)?.use { ExifInterface(it) } }
                .onFailure { if (it !is SecurityException) Log.w("PhotoLocations", "Cannot read $candidate", it) }
                .getOrNull()
            if (exif != null) return exif
        }
        return null
    }

    private fun exifDate(exif: ExifInterface): Long {
        val text = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME) ?: return 0
        return runCatching {
            LocalDateTime.parse(text.trim().take(19), EXIF_DATE).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrDefault(0)
    }

    @Synchronized
    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        val f = file(context)
        if (!f.exists()) return
        val out = HashMap<String, Entry>()
        runCatching {
            f.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size == 4) {
                    val lat = parts[1].toDoubleOrNull()
                    val lon = parts[2].toDoubleOrNull()
                    out[parts[0]] = Entry(if (lat != null && lon != null) LatLon(lat, lon) else null, parts[3].toLongOrNull() ?: 0)
                }
            }
        }.onFailure { Log.w("PhotoLocations", "Cannot read the index", it) }
        _entries.value = out
    }

    /** One line a photo: address, latitude, longitude (both "-" when none), date. */
    @Synchronized
    private fun save(context: Context) {
        val f = file(context)
        f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        runCatching {
            tmp.bufferedWriter().use { w ->
                for ((uri, e) in _entries.value) {
                    w.append(uri).append('\t')
                        .append(e.position?.lat?.toString() ?: "-").append('\t')
                        .append(e.position?.lon?.toString() ?: "-").append('\t')
                        .append(e.takenMillis.toString()).append('\n')
                }
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
        }.onFailure { Log.w("PhotoLocations", "Cannot save the index", it) }
    }

    private fun file(context: Context) = File(context.noBackupFilesDir, "map/locations.tsv")

    private val EXIF_DATE = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    private const val BATCH = 100
}
