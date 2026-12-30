// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import io.github.steve_linux.photograin.model.PhotoAddresses
import io.github.steve_linux.photograin.model.PhotoFile
import java.io.File
import java.io.InputStream
import java.util.zip.CRC32
import kotlinx.serialization.json.Json

/**
 * Knows a photo again when it is opened from another place (the Gallery, the file picker, another
 * app), so it has one edit and not one for each address (see [PhotoAddresses]). The photo is still
 * read from the address it was opened with: the system hides the GPS data from the Gallery's one.
 */
object SamePhoto {
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var loaded = false

    /** Reads the known addresses, once. Whatever finds a key from an address has to come after this. */
    fun load(context: Context) {
        if (loaded) return
        synchronized(RecipeStore.lock) {
            if (loaded) return
            val file = file(context)
            if (file.exists()) {
                runCatching { json.decodeFromString(PhotoAddresses.serializer(), file.readText()) }
                    .onSuccess { RecipeStore.addresses = it }
                    .onFailure { Log.w(TAG, "Cannot read the addresses", it) }
            }
            loaded = true
        }
    }

    /**
     * Looks, the first time [uri] is opened, for the same photo under other addresses, and joins
     * what they have: every edit is kept, as a version. Returns the version that [version] of
     * [uri] now is. Call it off the main thread. With [leaveOpen] nothing is done to the photo
     * that is open in the editor.
     */
    fun link(context: Context, uri: Uri, version: Int = 1, leaveOpen: Boolean = false): Int {
        load(context)
        val address = RecipeStore.addressKey(uri.toString())
        if (RecipeStore.addresses.knows(address)) return version
        return runCatching { find(context, uri, address, version, leaveOpen) }
            .onFailure { Log.w(TAG, "Cannot look for $uri elsewhere", it) }.getOrDefault(version)
    }

    /**
     * Keeps [uri] in the catalog for the sync to find the photo, unless the catalog has its
     * address in the Gallery: that one can be read for as long as the photo is there, while the
     * right to read another app's address may end with the app.
     */
    fun remember(context: Context, uri: Uri) {
        load(context)
        val catalog = CatalogStore.get(context)
        val known = catalog.value.photos[CatalogStore.keyOf(uri)]?.uri?.let(Uri::parse)
        if (known != null && known != uri && galleryId(known) != null && DevicePhotos.access(context) != DevicePhotos.Access.NONE) return
        catalog.remember(uri)
    }

    /**
     * The address to keep for the photo opened with [uri]. The right to read what another app
     * sends (the Gallery's "open with") ends with this app, so another known address of the photo
     * that can be read later too comes before it: from the file picker, or in the Gallery when the
     * app may read it. [uri] itself when there is none. Call it off the main thread.
     */
    fun lasting(context: Context, uri: Uri): Uri {
        load(context)
        if (lasts(context, uri)) return uri
        val key = RecipeStore.keyOf(uri.toString())
        val inGallery = if (Build.VERSION.SDK_INT >= 29 && galleryId(uri) == null) {
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
        } else uri
        val others = sequence {
            inGallery?.let(::galleryId)?.let { yield(ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it)) }
            CatalogStore.get(context).value.photos[key]?.uri?.let { yield(Uri.parse(it)) }
            yieldAll(Preferences(context).recents().filter { RecipeStore.keyOf(it.toString()) == key })
            yieldAll(context.contentResolver.persistedUriPermissions.map { it.uri }.filter { RecipeStore.keyOf(it.toString()) == key })
        }
        return others.firstOrNull { it != uri && lasts(context, it) && runCatching { open(context, it) }.isSuccess } ?: uri
    }

    /** Whether [uri] can be read after the app is started again, as far as permissions go. */
    private fun lasts(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "content") return true
        val id = galleryId(uri)
        if (id != null) {
            // The whole list and not the photo's own address, which answers for a passing right too.
            // It has the photos the app made even without access to the others.
            return runCatching {
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media._ID} = ?", arrayOf(id.toString()), null,
                )?.use { it.moveToFirst() } == true
            }.getOrDefault(false)
        }
        val tree = runCatching {
            if (DocumentsContract.isTreeUri(uri)) DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri)) else null
        }.getOrNull()
        return context.contentResolver.persistedUriPermissions.any { it.isReadPermission && (it.uri == uri || it.uri == tree) }
    }

    /** Whether the photo cannot be opened only because the right to read it is missing or has ended. */
    fun refused(context: Context, uri: Uri): Boolean = runCatching { open(context, uri) }.exceptionOrNull() is SecurityException

    /** Whether [uri] is an address of the phone's Gallery, which access to the photos opens. */
    fun isInGallery(uri: Uri): Boolean = galleryId(uri) != null

    /** What the photo was when it was last opened, for when it cannot be read. */
    fun known(context: Context, uri: Uri): PhotoFile? {
        load(context)
        return RecipeStore.addresses.files[RecipeStore.keyOf(uri.toString())]
    }

    private fun open(context: Context, uri: Uri) {
        (context.contentResolver.openInputStream(uri) ?: throw java.io.FileNotFoundException(uri.toString())).close()
    }

    private fun find(context: Context, uri: Uri, address: String, version: Int, leaveOpen: Boolean): Int {
        val (name, size) = identity(context, uri) ?: return version
        val sum = context.contentResolver.openInputStream(uri)?.use { checksum(it, size) } ?: return version
        val file = PhotoFile(name, size, sum)
        val gallery = galleryAddress(context, uri, file)
        val galleryKey = gallery?.let { RecipeStore.addressKey(it.toString()) }
        val others = mutableSetOf(address)
        val known = RecipeStore.addresses
        known.files.filterTo(mutableMapOf()) { it.value.sameAs(file) && !it.value.gallery }.keys.let(others::addAll)
        // Photos opened by earlier releases, whose addresses were never looked at.
        val catalog = CatalogStore.get(context)
        val opened = (catalog.value.photos.values.map { it.uri } + Preferences(context).recents().map(Uri::toString)).distinct()
        for (text in opened) {
            val key = RecipeStore.addressKey(text)
            if (key == address || known.knows(key)) continue
            val other = Uri.parse(text)
            // The Gallery's are told by their number, and two of them are two files.
            if (galleryId(other) != null) continue
            val (otherName, otherSize) = identities.getOrPut(text) { identity(context, other) ?: UNKNOWN }
            if (otherSize != size || !otherName.equals(name, ignoreCase = true)) continue
            val otherSum = runCatching { context.contentResolver.openInputStream(other)?.use { checksum(it, size) } }.getOrNull()
            if (otherSum == sum) others += key
        }
        val key = galleryKey ?: known.find(file) ?: address
        val kept = gallery?.takeIf { DevicePhotos.access(context) != DevicePhotos.Access.NONE } ?: uri
        return synchronized(RecipeStore.lock) {
            val open = RecipeStore.openPhoto?.let { RecipeStore.keyOf(it) }
            if (leaveOpen && open != null && (open == key || open in others)) return version
            val recipes = RecipeStore(context)
            // The edit of the photo being opened comes first, for its version to stay the one meant.
            var now = version
            for (other in others.sortedByDescending { it == address }) {
                if (other == key) continue
                val moved = recipes.join(other, key)
                if (other == address) now = moved[version] ?: version
                Preferences(context).joinMarks(other, key)
                catalog.update { it.join(other, key, kept.toString()) }
            }
            val next = RecipeStore.addresses.join(key, file.copy(gallery = galleryKey != null || known.files[key]?.gallery == true), others)
            write(context, next)
            RecipeStore.addresses = next
            now
        }
    }

    /** The photo's address in the Gallery, written as [DevicePhotos] does, if it is there and may be read. */
    private fun galleryAddress(context: Context, uri: Uri, file: PhotoFile): Uri? {
        fun address(id: Long) = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
        galleryId(uri)?.let { return address(it) }
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()?.let(::galleryId)?.let { return address(it) }
        }
        if (DevicePhotos.access(context) == DevicePhotos.Access.NONE) return null
        val columns = arrayOf(MediaStore.Images.Media._ID)
        val same = "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.SIZE} = ?"
        val found = context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, same, arrayOf(file.name, file.size.toString()), MediaStore.Images.Media._ID,
        )?.use { c -> buildList { while (c.moveToNext()) add(address(c.getLong(0))) } }.orEmpty()
        return found.firstOrNull { other ->
            runCatching { context.contentResolver.openInputStream(other)?.use { checksum(it, file.size) } }.getOrNull() == file.sum
        }
    }

    /** The number of a photo of the Gallery, whichever way its address is written; null for any other address. */
    private fun galleryId(uri: Uri): Long? {
        val path = uri.pathSegments
        if (uri.authority != MediaStore.AUTHORITY || path.size < 3 || !path[0].startsWith("external")) return null
        val rest = path.drop(1)
        return if (rest == listOf("images", "media", rest.last()) || rest == listOf("file", rest.last())) rest.last().toLongOrNull() else null
    }

    private fun identity(context: Context, uri: Uri): Pair<String, Long>? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst() || c.isNull(0) || c.isNull(1)) null else c.getString(0) to c.getLong(1)
        }
    }.getOrNull()?.takeIf { it.second > 0 }

    /**
     * A checksum of two pieces from the middle of the file, where the pixels are. The start and
     * the end are left out: there the system blanks the GPS data, for some addresses and not others.
     */
    internal fun checksum(input: InputStream, size: Long): Long? {
        val crc = CRC32()
        val buffer = ByteArray(minOf(PIECE, size / 8 + 1).toInt())
        var at = 0L
        for (start in longArrayOf(size / 2, size / 4 * 3)) {
            while (at < start) {
                val skipped = input.skip(start - at)
                if (skipped > 0) at += skipped else if (input.read() >= 0) at++ else return null
            }
            var filled = 0
            while (filled < buffer.size) {
                val n = input.read(buffer, filled, buffer.size - filled)
                if (n < 0) return null
                filled += n
            }
            at += filled
            crc.update(buffer)
        }
        return crc.value
    }

    /** Next to the recipes, so backed up with them. */
    private fun file(context: Context) = File(File(context.filesDir, "recipes"), "addresses.json")

    private fun write(context: Context, addresses: PhotoAddresses) {
        val file = file(context)
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(PhotoAddresses.serializer(), addresses))
        if (!tmp.renameTo(file)) {
            file.delete(); tmp.renameTo(file)
        }
    }

    /** Names and sizes asked for since the app started: some providers take a while to answer. */
    private val identities = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Long>>()
    private val UNKNOWN = "" to -1L
    private const val PIECE = 64 * 1024L
    private const val TAG = "SamePhoto"
}
