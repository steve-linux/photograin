// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import android.util.Log
import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.PhotoRecord
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * The albums, keywords and found content (see [Catalog]) in one file of the app's storage,
 * shared by every screen through [state]. Small enough to read whole at start.
 */
class CatalogStore private constructor(private val file: File) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<Catalog> = _state.asStateFlow()

    val value: Catalog get() = _state.value

    /** Whether [state] has changes that are not in the file yet. */
    private var unsaved = false

    /**
     * Changes the catalog. Work that makes many changes in a row passes [save] false, since the
     * whole file is written each time, and calls [save] every so often and at the end.
     */
    @Synchronized
    fun update(save: Boolean = true, transform: (Catalog) -> Catalog) {
        val next = transform(_state.value)
        if (next == _state.value) return
        if (save) write(next)
        unsaved = !save
        _state.value = next
    }

    /** Writes the changes made with `save = false`, if any. */
    @Synchronized
    fun save() {
        if (!unsaved) return
        write(_state.value)
        unsaved = false
    }

    fun createAlbum(name: String, uris: List<Uri> = emptyList()): String {
        val id = UUID.randomUUID().toString()
        update { it.createAlbum(id, name, uris.map(Uri::toString), now()) }
        return id
    }

    fun addToAlbum(id: String, uris: List<Uri>) = update { it.addToAlbum(id, uris.map(Uri::toString), now()) }

    fun removeFromAlbum(id: String, uris: List<Uri>) = update { it.removeFromAlbum(id, uris.map(Uri::toString), now()) }

    fun renameAlbum(id: String, name: String) = update { it.renameAlbum(id, name, now()) }

    fun deleteAlbum(id: String) = update { it.deleteAlbum(id) }

    fun keywords(uri: Uri): List<String> = value.keywords(keyOf(uri))

    fun setKeywords(uri: Uri, keywords: List<String>, save: Boolean = true) =
        update(save) { it.setKeywords(keyOf(uri), uri.toString(), keywords, now()) }

    fun editKeywords(uris: List<Uri>, added: List<String>, removed: List<String>) =
        update { it.editKeywords(uris.associate { u -> keyOf(u) to u.toString() }, added, removed, now()) }

    /** Remembers [uri] so that sync knows the photo even once it leaves the recent edits. */
    fun remember(uri: Uri, save: Boolean = true) {
        val key = keyOf(uri)
        if (value.photos[key]?.uri == uri.toString()) return
        update(save) { it.copy(photos = it.photos + (key to (it.photos[key]?.copy(uri = uri.toString()) ?: PhotoRecord(uri.toString())))) }
    }

    private fun read(): Catalog = runCatching {
        if (file.exists()) json.decodeFromString(Catalog.serializer(), file.readText()) else Catalog()
    }.onFailure { Log.w("CatalogStore", "Cannot read the catalog", it) }.getOrDefault(Catalog())

    private fun write(catalog: Catalog) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(json.encodeToString(Catalog.serializer(), catalog))
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        @Volatile private var instance: CatalogStore? = null

        fun get(context: Context): CatalogStore = instance ?: synchronized(this) {
            instance ?: CatalogStore(File(context.applicationContext.filesDir, "catalog.json")).also { instance = it }
        }

        fun keyOf(uri: Uri): String = RecipeStore.keyOf(uri.toString())

        private fun now() = System.currentTimeMillis()
    }
}
