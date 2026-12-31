// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import io.github.steve_linux.photograin.model.Album
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.SyncIndex
import io.github.steve_linux.photograin.model.SyncPlan
import io.github.steve_linux.photograin.model.SyncedAlbum
import io.github.steve_linux.photograin.model.SyncedPhoto
import io.github.steve_linux.photograin.model.SyncedVersion
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

/** Where sync keeps its files: a place that can read, write and delete small files by name. */
interface SyncTarget {
    fun read(name: String): ByteArray?
    fun write(name: String, bytes: ByteArray)
    fun delete(name: String)

    /** The files there are. */
    fun names(): List<String>
}

/**
 * A folder the person picked with the system's folder picker, kept with a persistable
 * permission: a local folder that Syncthing shares, or a folder of a cloud app that offers its
 * files to Android, such as Nextcloud's. Photograin itself never goes online.
 */
class SafFolderTarget(private val resolver: ContentResolver, private val tree: Uri) : SyncTarget {
    private val folder: String by lazy { folderId() }
    private val children: MutableMap<String, String> by lazy { list(folder) }

    override fun read(name: String): ByteArray? {
        val id = children[name] ?: return null
        return resolver.openInputStream(doc(id))?.use { it.readBytes() }
    }

    override fun write(name: String, bytes: ByteArray) {
        val existing = children[name]
        if (existing != null) {
            // "wt" truncates; a provider that does not know it gets the file made again.
            val written = runCatching {
                resolver.openOutputStream(doc(existing), "wt")?.use { it.write(bytes) } != null
            }.getOrDefault(false)
            if (written) return
            runCatching { DocumentsContract.deleteDocument(resolver, doc(existing)) }
            children.remove(name)
        }
        val created = DocumentsContract.createDocument(resolver, doc(folder), "application/json", name)
            ?: throw IOException("Cannot create $name")
        resolver.openOutputStream(created, "w")?.use { it.write(bytes) } ?: throw IOException("Cannot write $name")
        children[name] = DocumentsContract.getDocumentId(created)
    }

    override fun delete(name: String) {
        val id = children.remove(name) ?: return
        runCatching { DocumentsContract.deleteDocument(resolver, doc(id)) }
    }

    override fun names(): List<String> = children.keys.toList()

    /** The "Photograin" folder inside the one picked, made the first time. */
    private fun folderId(): String {
        val root = DocumentsContract.getTreeDocumentId(tree)
        list(root)[FOLDER]?.let { return it }
        val made = DocumentsContract.createDocument(resolver, doc(root), DocumentsContract.Document.MIME_TYPE_DIR, FOLDER)
            ?: throw IOException("Cannot create the sync folder")
        return DocumentsContract.getDocumentId(made)
    }

    private fun list(parent: String): MutableMap<String, String> {
        val out = mutableMapOf<String, String>()
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        resolver.query(uri, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) out.putIfAbsent(c.getString(1), c.getString(0))
        } ?: throw IOException("Cannot read the sync folder")
        return out
    }

    private fun doc(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)

    companion object {
        const val FOLDER = "Photograin sync"
    }
}

/**
 * Keeps the edits, versions, ratings, flags, color labels, keywords and albums of the photos in step with a
 * sync folder (see [SafFolderTarget]), so another phone with the same photos, or this one after
 * a reinstall, gets them back. The photos themselves stay where they are: each phone has its
 * own copy, found by file name and size (see [SyncPlan.fingerprint]).
 */
object Sync {
    data class Result(
        val uploaded: Int = 0,
        val downloaded: Int = 0,
        val merged: Int = 0,
        /** Photos with edits in the folder that are not on this phone (or that it may not read). */
        val missing: Int = 0,
        /** Photos and albums left as they are because this release cannot read what the folder has. */
        val unreadable: Int = 0,
        val error: String? = null,
        val time: Long = System.currentTimeMillis(),
    )

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val baseSerializer: KSerializer<Map<String, String>> = MapSerializer(String.serializer(), String.serializer())

    private fun prefs(context: Context) = context.getSharedPreferences("sync", Context.MODE_PRIVATE)

    fun folder(context: Context): Uri? = prefs(context).getString(KEY_FOLDER, null)?.let(Uri::parse)

    /** Remembers the folder [tree] (keeping access to it), or forgets the folder when null. */
    fun setFolder(context: Context, tree: Uri?) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        folder(context)?.takeIf { it != tree }?.let { old ->
            runCatching { context.contentResolver.releasePersistableUriPermission(old, flags) }
        }
        tree?.let { runCatching { context.contentResolver.takePersistableUriPermission(it, flags) } }
        prefs(context).edit().putString(KEY_FOLDER, tree?.toString()).remove(KEY_LAST).apply()
        // Another folder starts from nothing: what it holds is compared, not taken as already seen.
        baseFile(context).delete()
    }

    fun lastResult(context: Context): Result? = prefs(context).getString(KEY_LAST, null)?.let {
        runCatching { json.decodeFromString(StoredResult.serializer(), it).toResult() }.getOrNull()
    }

    /** Syncs with the chosen folder. Blocking: call from a background thread. */
    fun run(context: Context): Result {
        val tree = folder(context) ?: return Result(error = "no folder")
        if (!_running.compareAndSet(false, true)) return Result(error = "running")
        val result = try {
            sync(context.applicationContext, SafFolderTarget(context.contentResolver, tree))
        } catch (e: Exception) {
            Log.w("Sync", "Sync failed", e)
            Result(error = e.message ?: e.javaClass.simpleName)
        } finally {
            _running.value = false
        }
        prefs(context).edit().putString(KEY_LAST, json.encodeToString(StoredResult.serializer(), StoredResult.of(result))).apply()
        return result
    }

    internal fun sync(context: Context, target: SyncTarget, now: Long = System.currentTimeMillis()): Result {
        val recipes = RecipeStore(context)
        val preferences = Preferences(context)
        val catalog = CatalogStore.get(context)
        preferences.recents().forEach { SamePhoto.remember(context, it) }

        val base = readBase(context)
        // An empty list is one a folder app has not finished copying, or lost: like none at all.
        val stored = target.read(INDEX)?.decodeToString()?.takeIf { it.isNotBlank() }
            ?.let { json.decodeFromString(SyncIndex.serializer(), it) }
        val remoteLost = SyncPlan.isLost(base[BASE_ID], stored?.id)
        val remoteIndex = stored ?: SyncIndex(items = itemsIn(target))
        val indexId = remoteIndex.id.ifEmpty { UUID.randomUUID().toString() }
        val remote = remoteIndex.items.toMutableMap()

        // This phone's photos by fingerprint, and their documents.
        val uris = (catalog.value.photos.values.map { it.uri } + catalog.value.albums.flatMap { it.photos }).distinct().map(Uri::parse)
        val byFingerprint = mutableMapOf<String, Uri>()
        val fingerprintOf = mutableMapOf<String, String>()
        val localDocs = mutableMapOf<String, String>()
        val seenDocs = mutableMapOf<String, SyncedPhoto>()
        val identities = uris.mapNotNull { uri -> identity(context, uri)?.let { uri to it } }
        // The same photo at two addresses, from releases that kept an edit for each: joined first.
        for (same in identities.groupBy { (_, id) -> SyncPlan.fingerprint(id.first, id.second) }.values) {
            if (same.size > 1) same.forEach { (uri, _) -> SamePhoto.link(context, uri, leaveOpen = true) }
        }
        for ((uri, id) in identities) {
            val (name, size) = id
            val fp = SyncPlan.fingerprint(name, size)
            if (fp in byFingerprint) {
                if (sameKey(uri, byFingerprint.getValue(fp))) fingerprintOf[uri.toString()] = fp
                continue
            }
            byFingerprint[fp] = uri
            fingerprintOf[uri.toString()] = fp
            val doc = photoDoc(uri, fp, name, size, recipes, preferences, catalog)
            val item = SyncPlan.PHOTO + fp
            seenDocs[item] = doc
            // An edit that cannot be read is not sent as if it were none; the folder's may restore it.
            if (recipes.versions(uri).any { recipes.isUnreadable(uri, it.id) }) continue
            if (doc.hasContent || item in base) localDocs[item] = json.encodeToString(SyncedPhoto.serializer(), doc)
        }
        for (album in catalog.value.albums) {
            localDocs[SyncPlan.ALBUM + album.id] = json.encodeToString(SyncedAlbum.serializer(), albumDoc(album, fingerprintOf))
        }
        val local = localDocs.mapValues { SyncPlan.hash(it.value) }

        val plan = SyncPlan.plan(base, local, remote, remoteLost) { it.startsWith(SyncPlan.ALBUM) }
        val nextBase = base.toMutableMap()
        nextBase.keys.removeAll { it.startsWith(WAITING) }
        nextBase[BASE_ID] = indexId
        var uploaded = 0
        var downloaded = 0
        var merged = 0
        var unreadable = 0

        // The photos found missing are not read from the folder again until they change there.
        val knownMissing = readMissing(context)
        val nextMissing = mutableMapOf<String, MissingPhoto>()
        val devicePhotos by lazy { devicePhotos(context) }
        fun find(name: String, size: Long): Uri? = devicePhotos[PhotoKey(name.lowercase(Locale.ROOT), size)]

        fun upload(item: String, text: String) {
            target.write(file(item), text.toByteArray())
            val h = SyncPlan.hash(text)
            remote[item] = h
            nextBase[item] = h
        }

        for ((item, action) in plan) {
            val isPhoto = item.startsWith(SyncPlan.PHOTO)
            when (action) {
                SyncPlan.Action.NONE -> nextBase[item] = local.getValue(item)
                SyncPlan.Action.UPLOAD -> {
                    upload(item, localDocs.getValue(item)); uploaded++
                }
                SyncPlan.Action.DELETE_REMOTE -> {
                    target.delete(file(item)); remote.remove(item); nextBase.remove(item); uploaded++
                }
                SyncPlan.Action.DELETE_LOCAL -> {
                    catalog.deleteAlbum(item.removePrefix(SyncPlan.ALBUM)); nextBase.remove(item); downloaded++
                }
                SyncPlan.Action.DOWNLOAD, SyncPlan.Action.MERGE -> {
                    if (isPhoto && item !in seenDocs) {
                        val known = knownMissing[item]?.takeIf { it.hash == remote[item] }
                        if (known != null && find(known.name, known.size) == null) {
                            nextMissing[item] = known
                            continue
                        }
                    }
                    val text = target.read(file(item))?.decodeToString() ?: continue
                    val hash = SyncPlan.hash(text)
                    if (hash != remote[item]) {
                        // Most likely the folder app has copied the list and not the file yet, or
                        // the other way round: taking the file now would send an old edit back as
                        // if it were new. Still so after a day, it is the list that is wrong, as
                        // when two phones wrote it at once: the file is what counts.
                        val key = WAITING + item
                        val since = base[key]?.takeIf { it.startsWith("${remote[item]} ") } ?: "${remote[item]} $now"
                        if (now - since.substringAfter(' ').toLong() < WAIT_MS) {
                            nextBase[key] = since
                            continue
                        }
                        remote[item] = hash
                        if (hash == local[item]) {
                            nextBase[item] = hash
                            continue
                        }
                    }
                    if (isPhoto) {
                        val theirs = decode(SyncedPhoto.serializer(), text)
                        val versions = theirs?.versions?.mapNotNull { v -> EditState.fromJson(v.recipe)?.let { v.name to it } }
                        // Damaged, or made by a newer release: applying it would wipe the edit here.
                        if (theirs == null || versions?.size != theirs.versions.size) {
                            unreadable++
                            continue
                        }
                        val uri = byFingerprint[theirs.fingerprint] ?: find(theirs.name, theirs.size)
                        if (uri == null) {
                            nextMissing[item] = MissingPhoto(theirs.name, theirs.size, remote.getValue(item))
                            continue
                        }
                        byFingerprint.putIfAbsent(theirs.fingerprint, uri)
                        // What is on the phone and not in the plan (an edit that cannot be read, a
                        // photo only now found) is joined to theirs, never replaced by it.
                        val applied: SyncedPhoto? = synchronized(RecipeStore.lock) {
                            val mine = photoDoc(uri, theirs.fingerprint, theirs.name, theirs.size, recipes, preferences, catalog)
                            // Open in the editor, or changed since the plan was made: left for the next sync.
                            // An edit made by a newer release is not swapped for none.
                            val kept = theirs.versions.isEmpty() && recipes.versions(uri).any { recipes.isUnreadable(uri, it.id) }
                            if (kept || RecipeStore.openPhoto?.let { sameKey(Uri.parse(it), uri) } == true || seenDocs[item]?.let { it != mine } == true) {
                                null
                            } else {
                                val join = action == SyncPlan.Action.MERGE || (item !in localDocs && mine.hasContent)
                                (if (join) mine.mergedWith(theirs) else theirs).also { applyPhoto(uri, it, recipes, preferences, catalog) }
                            }
                        }
                        when {
                            applied == null -> Unit
                            applied === theirs -> {
                                nextBase[item] = remote.getValue(item); downloaded++
                            }
                            else -> {
                                upload(item, json.encodeToString(SyncedPhoto.serializer(), applied)); merged++
                            }
                        }
                    } else {
                        val theirs = decode(SyncedAlbum.serializer(), text)
                        if (theirs == null) {
                            unreadable++
                            continue
                        }
                        val chosen = if (action == SyncPlan.Action.MERGE && item in localDocs) {
                            json.decodeFromString(SyncedAlbum.serializer(), localDocs.getValue(item)).mergedWith(theirs)
                        } else {
                            theirs
                        }
                        applyAlbum(context, chosen, byFingerprint, catalog)
                        if (action == SyncPlan.Action.MERGE) {
                            upload(item, json.encodeToString(SyncedAlbum.serializer(), chosen)); merged++
                        } else {
                            nextBase[item] = remote.getValue(item); downloaded++
                        }
                    }
                }
            }
        }
        catalog.save()
        if (stored == null || remote != remoteIndex.items) {
            target.write(INDEX, json.encodeToString(SyncIndex.serializer(), SyncIndex(items = remote, id = indexId)).toByteArray())
        } else if (stored.id.isEmpty()) {
            // The list of an older release has no id, and gets one with the next change.
            nextBase.remove(BASE_ID)
        }
        writeBase(context, nextBase)
        writeMissing(context, nextMissing)
        return Result(uploaded, downloaded, merged, nextMissing.size, unreadable)
    }

    private fun <T> decode(serializer: KSerializer<T>, text: String): T? =
        runCatching { json.decodeFromString(serializer, text) }.onFailure { Log.w("Sync", "Cannot read an item", it) }.getOrNull()

    /** The folder's list made again from its files, when the list itself is gone. */
    private fun itemsIn(target: SyncTarget): Map<String, String> = target.names()
        .filter { it.endsWith(".json") && (it.startsWith(SyncPlan.PHOTO) || it.startsWith(SyncPlan.ALBUM)) }
        .mapNotNull { name -> target.read(name)?.let { name.removeSuffix(".json") to SyncPlan.hash(it.decodeToString()) } }
        .toMap()

    private fun photoDoc(
        uri: Uri, fp: String, name: String, size: Long,
        recipes: RecipeStore, preferences: Preferences, catalog: CatalogStore,
    ): SyncedPhoto {
        val versions = recipes.versions(uri).filterNot { recipes.isUnreadable(uri, it.id) }.map { v ->
            SyncedVersion(v.name, (recipes.load(uri, v.id) ?: EditState()).toJson())
        }
        // A photo with only an untouched first version has no edit to carry.
        val edits = if (versions.size == 1 && versions[0].name == null && versions[0].recipe == EditState().toJson()) {
            emptyList()
        } else {
            versions
        }
        return SyncedPhoto(fp, name, size, edits, preferences.rating(uri), preferences.flag(uri), catalog.keywords(uri), preferences.label(uri))
    }

    /** Whether the two addresses are known to be of the same photo. */
    private fun sameKey(a: Uri, b: Uri): Boolean = CatalogStore.keyOf(a) == CatalogStore.keyOf(b)

    private fun albumDoc(album: Album, fingerprintOf: Map<String, String>): SyncedAlbum =
        SyncedAlbum(album.id, album.name, (album.photos.mapNotNull { fingerprintOf[it] } + album.elsewhere).distinct())

    private fun applyPhoto(uri: Uri, doc: SyncedPhoto, recipes: RecipeStore, preferences: Preferences, catalog: CatalogStore) {
        // Only documents whose every recipe can be read get here.
        recipes.replaceAll(uri, doc.versions.map { it.name to (EditState.fromJson(it.recipe) ?: return) })
        preferences.setRating(uri, doc.rating.coerceIn(0, 5))
        preferences.setFlag(uri, doc.flag)
        preferences.setLabel(uri, doc.label)
        catalog.remember(uri, save = false)
        catalog.setKeywords(uri, doc.keywords, save = false)
        if (doc.versions.isNotEmpty() && preferences.recents().none { sameKey(it, uri) }) preferences.addRecent(uri)
    }

    private fun applyAlbum(context: Context, doc: SyncedAlbum, byFingerprint: MutableMap<String, Uri>, catalog: CatalogStore) {
        val here = mutableListOf<String>()
        val elsewhere = mutableListOf<String>()
        for (fp in doc.photos) {
            val uri = byFingerprint[fp]
            if (uri != null) here += uri.toString() else elsewhere += fp
        }
        val now = System.currentTimeMillis()
        catalog.update(save = false) { c ->
            val album = Album(doc.id, doc.name, here, now, elsewhere)
            if (c.album(doc.id) == null) c.copy(albums = c.albums + album)
            else c.copy(albums = c.albums.map { if (it.id == doc.id) album else it })
        }
    }

    /** The photo's file name and size, which make its fingerprint. */
    private fun identity(context: Context, uri: Uri): Pair<String, Long>? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (!c.moveToFirst() || c.isNull(0) || c.isNull(1)) null else c.getString(0) to c.getLong(1)
        }
    }.getOrNull()

    /** A photo's file name, in lower case as in its fingerprint, and size. */
    private data class PhotoKey(val name: String, val size: Long)

    /** The photos the Gallery may read, by file name and size: one query instead of one for each photo looked for. */
    private fun devicePhotos(context: Context): Map<PhotoKey, Uri> {
        if (DevicePhotos.access(context) == DevicePhotos.Access.NONE) return emptyMap()
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val columns = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.SIZE)
        val out = HashMap<PhotoKey, Uri>()
        runCatching {
            context.contentResolver.query(collection, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.isNull(1) || c.isNull(2)) continue
                    out.putIfAbsent(PhotoKey(c.getString(1).lowercase(Locale.ROOT), c.getLong(2)), ContentUris.withAppendedId(collection, c.getLong(0)))
                }
            }
        }
        return out
    }

    /** A photo of the folder that is not on this phone, as it was when its item had the checksum [hash]. */
    @kotlinx.serialization.Serializable
    private data class MissingPhoto(val name: String, val size: Long, val hash: String)

    private val missingSerializer = MapSerializer(String.serializer(), MissingPhoto.serializer())

    /** In the cache: losing it only means reading those items again. */
    private fun missingFile(context: Context) = File(context.cacheDir, "sync-missing.json")

    private fun readMissing(context: Context): Map<String, MissingPhoto> = runCatching {
        json.decodeFromString(missingSerializer, missingFile(context).readText())
    }.getOrDefault(emptyMap())

    private fun writeMissing(context: Context, missing: Map<String, MissingPhoto>) {
        runCatching { missingFile(context).writeText(json.encodeToString(missingSerializer, missing)) }
    }

    private fun baseFile(context: Context) = File(context.filesDir, "sync-base.json")

    private fun readBase(context: Context): Map<String, String> = runCatching {
        json.decodeFromString(baseSerializer, baseFile(context).readText())
    }.getOrDefault(emptyMap())

    private fun writeBase(context: Context, base: Map<String, String>) {
        val file = baseFile(context)
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(baseSerializer, base))
        if (!tmp.renameTo(file)) {
            file.delete(); tmp.renameTo(file)
        }
    }

    private fun file(item: String) = "$item.json"

    private const val INDEX = "index.json"

    /** Where the record of the last sync keeps the id of the folder's list. */
    private const val BASE_ID = "#index"

    /** Marks, there too, an item whose file does not match the list, with the list's checksum and since when. */
    private const val WAITING = "?"
    private const val WAIT_MS = 24 * 60 * 60 * 1000L
    private const val KEY_FOLDER = "folder"
    private const val KEY_LAST = "last"

    @kotlinx.serialization.Serializable
    private data class StoredResult(
        val uploaded: Int, val downloaded: Int, val merged: Int, val missing: Int, val error: String? = null, val time: Long,
        val unreadable: Int = 0,
    ) {
        fun toResult() = Result(uploaded, downloaded, merged, missing, unreadable, error, time)

        companion object {
            fun of(r: Result) = StoredResult(r.uploaded, r.downloaded, r.merged, r.missing, r.error, r.time, r.unreadable)
        }
    }
}
