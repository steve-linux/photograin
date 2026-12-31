// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import io.github.steve_linux.photograin.model.EditState
import io.github.steve_linux.photograin.model.PhotoAddresses
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** One edit of a photo: [id] 1 is the photo's first edit, the others are duplicates of it. */
data class RecipeVersion(val id: Int, val name: String? = null)

/**
 * Keeps each photo's recipes in app storage, keyed by its URI. The original file is never
 * modified, and reopening the photo restores the edit exactly as it was left.
 *
 * A photo can have several versions, each its own recipe on the same original, like
 * Darktable's duplicates. Version 1 lives in the file older releases used, so their edits
 * open as version 1; the others, and the versions' names, sit in files next to it.
 *
 * Several screens and the sync each make their own store on the same folder: every operation
 * holds [lock], so one never reads what another has half written.
 *
 * A recipe this version cannot read (damaged, or made by a newer release) is never lost: before
 * its file is replaced or deleted, a copy is set aside next to it with the [UNREADABLE] ending.
 */
class RecipeStore(private val dir: File) {
    constructor(context: Context) : this(File(context.filesDir, "recipes")) {
        SamePhoto.load(context)
    }

    init {
        dir.mkdirs()
    }

    fun load(uri: Uri, version: Int = 1): EditState? = load(keyOf(uri), version)

    fun save(uri: Uri, state: EditState, version: Int = 1) = save(keyOf(uri), state, version)

    /** The photo's versions in order; always at least version 1. */
    fun versions(uri: Uri): List<RecipeVersion> = versions(keyOf(uri))

    /** Adds a version holding [state] and returns its id. */
    fun create(uri: Uri, state: EditState): Int = create(keyOf(uri), state)

    /** Removes [version]; removing version 1 moves the next one into its place. Returns the ids now in use. */
    fun delete(uri: Uri, version: Int): List<RecipeVersion> = delete(keyOf(uri), version)

    fun rename(uri: Uri, version: Int, name: String?) = rename(keyOf(uri), version, name)

    /** Replaces every version of the photo with [versions] (name and edit), as a sync brings them. */
    fun replaceAll(uri: Uri, versions: List<Pair<String?, EditState>>) = replaceAll(keyOf(uri), versions)

    /** Whether the photo has a recipe for [version] that this release cannot read; [load] gives null for it. */
    fun isUnreadable(uri: Uri, version: Int = 1): Boolean = isUnreadable(keyOf(uri), version)

    internal fun isUnreadable(key: String, version: Int): Boolean = synchronized(lock) {
        recipeFile(key, version).exists() && load(key, version) == null
    }

    internal fun replaceAll(key: String, versions: List<Pair<String?, EditState>>) = synchronized(lock) {
        for (v in versions(key).drop(1)) remove(recipeFile(key, v.id))
        remove(recipeFile(key, 1))
        writeIndex(key, VersionIndex())
        val list = versions.ifEmpty { listOf(null to EditState()) }
        save(key, list[0].second, 1)
        rename(key, 1, list[0].first)
        for ((name, state) in list.drop(1)) rename(key, create(key, state), name)
    }

    internal fun load(key: String, version: Int): EditState? = synchronized(lock) {
        val file = recipeFile(key, version)
        if (!file.exists()) return null
        EditState.fromJson(file.readText()).also { if (it != null) readable += file.path else readable -= file.path }
    }

    internal fun save(key: String, state: EditState, version: Int) = synchronized(lock) {
        val file = recipeFile(key, version)
        // An untouched first version needs no file; a duplicate keeps its own so it still exists.
        if (version == 1 && state == EditState()) remove(file) else writeRecipe(file, state)
    }

    internal fun versions(key: String): List<RecipeVersion> = synchronized(lock) {
        val index = readIndex(key)
        (listOf(1) + index.extra).map { RecipeVersion(it, index.names[it]) }
    }

    internal fun create(key: String, state: EditState): Int = synchronized(lock) {
        val index = readIndex(key)
        val id = (index.extra.maxOrNull() ?: 1) + 1
        writeRecipe(recipeFile(key, id), state)
        writeIndex(key, index.copy(extra = index.extra + id))
        id
    }

    internal fun delete(key: String, version: Int): List<RecipeVersion> = synchronized(lock) {
        val index = readIndex(key)
        if (version == 1) {
            val next = index.extra.firstOrNull() ?: run {
                remove(recipeFile(key, 1))
                writeIndex(key, VersionIndex())
                return versions(key)
            }
            remove(recipeFile(key, 1))
            recipeFile(key, next).renameTo(recipeFile(key, 1))
            readable -= recipeFile(key, next).path
            val names = index.names - 1 - next + listOfNotNull(index.names[next]?.let { 1 to it })
            writeIndex(key, VersionIndex(index.extra - next, names))
        } else if (version in index.extra) {
            remove(recipeFile(key, version))
            writeIndex(key, VersionIndex(index.extra - version, index.names - version))
        }
        versions(key)
    }

    internal fun rename(key: String, version: Int, name: String?) = synchronized(lock) {
        val index = readIndex(key)
        val clean = name?.trim()?.takeIf { it.isNotEmpty() }
        writeIndex(key, index.copy(names = if (clean == null) index.names - version else index.names + (version to clean)))
    }

    /**
     * Moves every version of the photo [from] to [to], after those that are there; an edit both
     * have is kept once. The files are moved as they are, so also those this release cannot read.
     * Returns the version of [to] that each version of [from] now is.
     */
    internal fun join(from: String, to: String): Map<Int, Int> = synchronized(lock) {
        val theirs = readIndex(from)
        val ids = listOf(1) + theirs.extra
        val fresh = !recipeFile(to, 1).exists() && readIndex(to) == VersionIndex()
        val moved = mutableMapOf<Int, Int>()
        for (id in ids) {
            val file = recipeFile(from, id)
            val index = readIndex(to)
            if (!file.exists() && (id == 1 || fresh)) {
                // Untouched: there is no edit to move, and the first one there is the nearest thing.
                moved[id] = 1
                continue
            }
            val text = if (file.exists()) file.readText() else EditState().toJson()
            val same = (listOf(1) + index.extra).firstOrNull { recipeFile(to, it).let { f -> f.exists() && f.readText() == text } }
            if (same != null) {
                moved[id] = same
                file.delete()
            } else {
                val next = if (id == 1 && fresh) 1 else (index.extra.maxOrNull() ?: 1) + 1
                write(recipeFile(to, next), text)
                file.delete()
                val name = theirs.names[id]
                writeIndex(to, VersionIndex(if (next == 1) index.extra else index.extra + next, if (name == null) index.names else index.names + (next to name)))
                moved[id] = next
            }
            readable -= file.path
        }
        writeIndex(from, VersionIndex())
        moved
    }

    private fun readIndex(key: String): VersionIndex {
        val file = File(dir, "$key.versions.json")
        if (!file.exists()) return VersionIndex()
        return runCatching { json.decodeFromString<VersionIndex>(file.readText()) }.getOrDefault(VersionIndex())
    }

    private fun writeIndex(key: String, index: VersionIndex) {
        val file = File(dir, "$key.versions.json")
        if (index == VersionIndex()) file.delete() else write(file, json.encodeToString(index))
    }

    private fun writeRecipe(file: File, state: EditState) {
        setAside(file)
        write(file, state.toJson())
        readable += file.path
    }

    private fun remove(file: File) {
        setAside(file)
        file.delete()
        readable -= file.path
    }

    /** Keeps a copy of the recipe in [file] if this release cannot read it. */
    private fun setAside(file: File) {
        if (file.path in readable || !file.exists() || EditState.fromJson(file.readText()) != null) return
        val copy = generateSequence(1) { it + 1 }
            .map { File(dir, file.name + (if (it == 1) "" else ".$it") + UNREADABLE) }
            .first { !it.exists() }
        file.copyTo(copy)
    }

    private fun write(file: File, text: String) {
        val tmp = File(dir, file.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) throw IOException("Cannot write ${file.name}")
    }

    private fun recipeFile(key: String, version: Int) = File(dir, if (version == 1) "$key.json" else "$key.v$version.json")

    private fun keyOf(uri: Uri): String = keyOf(uri.toString())

    @Serializable
    private data class VersionIndex(val extra: List<Int> = emptyList(), val names: Map<Int, String> = emptyMap())

    internal companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Held by every operation on the recipes, whichever store does it. */
        val lock = Any()

        /** The files known to hold a recipe that can be read, so saving need not check them again. */
        private val readable = mutableSetOf<String>()

        const val UNREADABLE = ".unreadable"

        /**
         * The photo open in the editor, whose edit in memory is newer than its files: the sync
         * leaves it for next time. Set, and read, before touching the photo's recipes.
         */
        @Volatile var openPhoto: String? = null

        /** The photos known under more than one address (see [SamePhoto]). */
        @Volatile var addresses = PhotoAddresses()

        /** The key a photo's edit is filed under. */
        fun keyOf(uri: String): String = addresses.keyOf(addressKey(uri))

        /** The key of the address alone, whatever else is known of its photo. */
        fun addressKey(uri: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray())
            // Written out by hand: formatting each byte as text is slow, and the Gallery's search
            // works out the key of every photo on the phone.
            val out = CharArray(digest.size * 2)
            for (i in digest.indices) {
                val b = digest[i].toInt() and 0xff
                out[2 * i] = HEX[b ushr 4]
                out[2 * i + 1] = HEX[b and 0x0f]
            }
            return String(out)
        }

        private val HEX = "0123456789abcdef".toCharArray()
    }
}
