// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import io.github.steve_linux.photograin.model.Album
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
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

/** Where sync keeps its files: a place that can read, write and delete small files by name. */
interface SyncTarget {
    fun read(name: String): ByteArray?
    fun write(name: String, bytes: ByteArray)
    fun delete(name: String)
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

    internal fun sync(context: Context, target: SyncTarget): Result {
        val recipes = RecipeStore(context)
        val preferences = Preferences(context)
        val catalog = CatalogStore.get(context)
        preferences.recents().forEach(catalog::remember)

        val base = readBase(context)
        val remoteIndex = target.read(INDEX)?.let { json.decodeFromString(SyncIndex.serializer(), it.decodeToString()) } ?: SyncIndex()
        val remote = remoteIndex.items.toMutableMap()

        // This phone's photos by fingerprint, and their documents.
        val uris = (catalog.value.photos.values.map { it.uri } + catalog.value.albums.flatMap { it.photos }).distinct().map(Uri::parse)
        val byFingerprint = mutableMapOf<String, Uri>()
        val fingerprintOf = mutableMapOf<String, String>()
        val localDocs = mutableMapOf<String, String>()
        for (uri in uris) {
            val (name, size) = identity(context, uri) ?: continue
            val fp = SyncPlan.fingerprint(name, size)
            if (fp in byFingerprint) continue
            byFingerprint[fp] = uri
            fingerprintOf[uri.toString()] = fp
            val doc = photoDoc(uri, fp, name, size, recipes, preferences, catalog)
            val item = SyncPlan.PHOTO + fp
            if (doc.versions.isNotEmpty() || doc.rating != 0 || doc.flag != PhotoLibraryQuery.Flag.NONE ||
                doc.label != PhotoLibraryQuery.ColorLabel.NONE || doc.keywords.isNotEmpty() || item in base
            ) {
                localDocs[item] = json.encodeToString(SyncedPhoto.serializer(), doc)
            }
        }
        for (album in catalog.value.albums) {
            localDocs[SyncPlan.ALBUM + album.id] = json.encodeToString(SyncedAlbum.serializer(), albumDoc(album, fingerprintOf))
        }
        val local = localDocs.mapValues { SyncPlan.hash(it.value) }

        val plan = SyncPlan.plan(base, local, remote) { it.startsWith(SyncPlan.ALBUM) }
        val nextBase = base.toMutableMap()
        var uploaded = 0
        var downloaded = 0
        var merged = 0
        var missing = 0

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
                    val text = target.read(file(item))?.decodeToString() ?: continue
                    if (isPhoto) {
                        val theirs = json.decodeFromString(SyncedPhoto.serializer(), text)
                        val uri = byFingerprint[theirs.fingerprint] ?: find(context, theirs.name, theirs.size)
                        if (uri == null) {
                            missing++
                            continue
                        }
                        val chosen = if (action == SyncPlan.Action.MERGE) {
                            json.decodeFromString(SyncedPhoto.serializer(), localDocs.getValue(item)).mergedWith(theirs)
                        } else {
                            theirs
                        }
                        applyPhoto(uri, chosen, recipes, preferences, catalog)
                        if (action == SyncPlan.Action.MERGE) {
                            upload(item, json.encodeToString(SyncedPhoto.serializer(), chosen)); merged++
                        } else {
                            nextBase[item] = remote.getValue(item); downloaded++
                        }
                    } else {
                        val theirs = json.decodeFromString(SyncedAlbum.serializer(), text)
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
        if (remote != remoteIndex.items) {
            target.write(INDEX, json.encodeToString(SyncIndex.serializer(), SyncIndex(items = remote)).toByteArray())
        }
        writeBase(context, nextBase)
        return Result(uploaded, downloaded, merged, missing)
    }

    private fun photoDoc(
        uri: Uri, fp: String, name: String, size: Long,
        recipes: RecipeStore, preferences: Preferences, catalog: CatalogStore,
    ): SyncedPhoto {
        val versions = recipes.versions(uri).map { v ->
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

    private fun albumDoc(album: Album, fingerprintOf: Map<String, String>): SyncedAlbum =
        SyncedAlbum(album.id, album.name, (album.photos.mapNotNull { fingerprintOf[it] } + album.elsewhere).distinct())

    private fun applyPhoto(uri: Uri, doc: SyncedPhoto, recipes: RecipeStore, preferences: Preferences, catalog: CatalogStore) {
        recipes.replaceAll(uri, doc.versions.map { it.name to (EditState.fromJson(it.recipe) ?: EditState()) })
        preferences.setRating(uri, doc.rating.coerceIn(0, 5))
        preferences.setFlag(uri, doc.flag)
        preferences.setLabel(uri, doc.label)
        catalog.remember(uri)
        catalog.setKeywords(uri, doc.keywords)
        if (doc.versions.isNotEmpty() && uri !in preferences.recents()) preferences.addRecent(uri)
    }

    private fun applyAlbum(context: Context, doc: SyncedAlbum, byFingerprint: MutableMap<String, Uri>, catalog: CatalogStore) {
        val here = mutableListOf<String>()
        val elsewhere = mutableListOf<String>()
        for (fp in doc.photos) {
            val uri = byFingerprint[fp]
            if (uri != null) here += uri.toString() else elsewhere += fp
        }
        val now = System.currentTimeMillis()
        catalog.update { c ->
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

    /** A photo on this phone with that file name and size, if the Gallery may read it. */
    private fun find(context: Context, name: String, size: Long): Uri? {
        if (DevicePhotos.access(context) == DevicePhotos.Access.NONE) return null
        val collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        return runCatching {
            context.contentResolver.query(
                collection, arrayOf(MediaStore.Images.Media._ID),
                "${MediaStore.Images.Media.DISPLAY_NAME} = ? AND ${MediaStore.Images.Media.SIZE} = ?",
                arrayOf(name, size.toString()), null,
            )?.use { c -> if (c.moveToFirst()) android.content.ContentUris.withAppendedId(collection, c.getLong(0)) else null }
        }.getOrNull()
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
    private const val KEY_FOLDER = "folder"
    private const val KEY_LAST = "last"

    @kotlinx.serialization.Serializable
    private data class StoredResult(
        val uploaded: Int, val downloaded: Int, val merged: Int, val missing: Int, val error: String? = null, val time: Long,
    ) {
        fun toResult() = Result(uploaded, downloaded, merged, missing, error, time)

        companion object {
            fun of(r: Result) = StoredResult(r.uploaded, r.downloaded, r.merged, r.missing, r.error, r.time)
        }
    }
}
