// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import io.github.steve_linux.photograin.model.CubeLut
import io.github.steve_linux.photograin.model.DcpCamera
import io.github.steve_linux.photograin.model.DcpProfile
import io.github.steve_linux.photograin.model.LightroomImport
import io.github.steve_linux.photograin.model.LightroomPreset
import io.github.steve_linux.photograin.model.Preset
import io.github.steve_linux.photograin.model.Profile
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream

/**
 * A LUT in the library. An imported one's [id] is the SHA-256 of its file, so importing the same
 * file twice is a no-op; a [builtIn] one ships with the app (see [BuiltInLuts]) and cannot be
 * deleted.
 */
@Serializable
data class LutEntry(val id: String, val name: String, val builtIn: Boolean = false)

/**
 * Imported .cube LUTs and the user's presets, kept in app storage. LUTs are copied in, so they
 * keep working after the original file is moved or deleted.
 */
class LookLibrary(private val context: Context) {
    private val lutDir = File(context.filesDir, "luts").apply { mkdirs() }
    private val lutIndex = File(lutDir, "index.json")
    private val presets = PresetStore(File(context.filesDir, "presets.json"))

    /** The bundled looks, then the imported LUTs in the order they were imported. */
    fun luts(): List<LutEntry> = builtIn() + imported()

    private fun builtIn() = BuiltInLuts.ALL.map { LutEntry(it.id, context.getString(it.name), builtIn = true) }

    private fun imported(): List<LutEntry> = readList(lutIndex, LutEntry.serializer())

    /**
     * Imports the file at [uri]: a .cube or .dcp file (see [importLut]), or a zip of .cube files
     * such as Photograin's LUT pack, whose tables are all added. Returns the LUTs added, in the
     * zip's order; throws [IOException] with a reason if nothing usable was found.
     */
    fun importLuts(uri: Uri): List<LutEntry> {
        val raw = readLimited(uri, MAX_PACK_BYTES)
        if (!isZip(raw)) return listOf(importLut(uri, raw))
        val added = ArrayList<LutEntry>()
        var entries = 0
        var total = 0L
        ZipInputStream(raw.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name.substringAfterLast('/')
                // Skips folders, macOS resource forks and anything that is not a table.
                if (entry.isDirectory || name.startsWith(".") || !name.endsWith(".cube", ignoreCase = true)) continue
                if (++entries > MAX_PACK_ENTRIES) throw IOException("Too many files in the zip")
                val bytes = readEntry(zip)
                total += bytes.size
                if (total > MAX_PACK_UNPACKED) throw IOException("The zip is too large once unpacked")
                // One bad table does not stop the others.
                runCatching { addCube(bytes, name.substringBeforeLast('.')) }.getOrNull()?.let(added::add)
            }
        }
        if (added.isEmpty()) throw IOException("The zip holds no valid .cube file")
        return added
    }

    private fun isZip(bytes: ByteArray) =
        bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() && bytes[2] == 3.toByte() && bytes[3] == 4.toByte()

    /** The current zip entry, at most [MAX_LUT_BYTES] whatever its header claims. */
    private fun readEntry(zip: ZipInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_LUT_BYTES) throw IOException("File too large")
        }
        return out.toByteArray()
    }

    /** Validates and stores the .cube text [bytes], named after its title or [fallbackName]. */
    private fun addCube(bytes: ByteArray, fallbackName: String): LutEntry {
        val lut = try {
            CubeLut.parse(bytes.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message, e)
        }
        val id = sha256(bytes)
        imported().firstOrNull { it.id == id }?.let { return it }
        File(lutDir, "$id.cube").writeBytes(bytes)
        val entry = LutEntry(id, lut.title ?: fallbackName.ifBlank { "LUT" })
        writeList(lutIndex, LutEntry.serializer(), imported() + entry)
        // Not cached: a pack adds dozens of tables at once, and most are never used.
        return entry
    }

    /**
     * Copies and validates the .cube file at [uri]; throws [IOException] with a reason if it is
     * not usable. A DNG camera profile (.dcp) is baked into a .cube table first (see DcpProfile).
     */
    fun importLut(uri: Uri): LutEntry = importLut(uri, readLimited(uri, MAX_LUT_BYTES))

    private fun importLut(uri: Uri, content: ByteArray): LutEntry {
        if (content.size > MAX_LUT_BYTES) throw IOException("File too large")
        var dcp: ByteArray? = null
        val bytes = content.let { raw ->
            if (!DcpProfile.isDcp(raw)) return@let raw
            dcp = raw
            val profile = try {
                DcpProfile.parse(raw)
            } catch (e: IllegalArgumentException) {
                throw IOException(e.message, e)
            }
            if (profile.isEmpty) throw IOException("The camera profile has no color or tone rendering")
            profile.toCube().toByteArray()
        }
        val lut = try {
            CubeLut.parse(bytes.decodeToString())
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message, e)
        }
        val id = sha256(bytes)
        // The profile itself is kept too: its color matrices apply when developing RAW files.
        dcp?.let { File(lutDir, "$id.dcp").writeBytes(it) }
        cache.remove(id)
        imported().firstOrNull { it.id == id }?.let { return it }
        File(lutDir, "$id.cube").writeBytes(bytes)
        val name = lut.title ?: ImageLoader.queryName(context, uri)?.substringBeforeLast('.') ?: "LUT"
        val entry = LutEntry(id, name)
        writeList(lutIndex, LutEntry.serializer(), imported() + entry)
        cache[id] = lut.withCamera(dcp?.let(::cameraOf))
        return entry
    }

    /** The parsed LUT, or null if it is missing (deleted, or a recipe from another device). */
    fun loadLut(id: String): CubeLut? = cache[id] ?: if (BuiltInLuts.isBuiltIn(id)) loadBuiltIn(id) else runCatching {
        val dcp = File(lutDir, "$id.dcp").takeIf { it.isFile }?.readBytes()
        CubeLut.parse(File(lutDir, "$id.cube").readText()).withCamera(dcp?.let(::cameraOf))
    }.getOrNull()?.also { cache[id] = it }

    private fun loadBuiltIn(id: String): CubeLut? {
        val look = BuiltInLuts.byId(id) ?: return null
        return runCatching {
            context.assets.open(BuiltInLuts.assetPath(look)).use { CubeLut.parse(it.readBytes().decodeToString()) }
        }.getOrNull()?.also { cache[id] = it }
    }

    private fun cameraOf(dcp: ByteArray): DcpCamera? = runCatching { DcpProfile.parse(dcp).camera }.getOrNull()

    /** The imported table [profile] uses, or null for a built-in profile or a missing table. */
    fun profileLut(profile: Profile): CubeLut? = profile.lutId?.let(::loadLut)

    fun deleteLut(id: String) {
        if (BuiltInLuts.isBuiltIn(id)) return
        writeList(lutIndex, LutEntry.serializer(), imported().filter { it.id != id })
        File(lutDir, "$id.cube").delete()
        File(lutDir, "$id.dcp").delete()
        cache.remove(id)
    }

    /**
     * Converts the Lightroom preset at [uri] (.xmp or .lrtemplate) and saves it among the
     * user's presets, named as in the file or after the file. Throws [IOException] with a
     * reason if the file cannot be read or is not a preset.
     */
    fun importLightroomPreset(uri: Uri): Pair<Preset, LightroomImport> {
        val text = readLimited(uri, MAX_PRESET_BYTES).decodeToString()
        val result = try {
            LightroomPreset.import(text)
        } catch (e: IllegalArgumentException) {
            throw IOException(e.message, e)
        }
        val fileName = ImageLoader.queryName(context, uri)?.substringBeforeLast('.')?.takeIf { it.isNotBlank() } ?: "Lightroom"
        return presets.save(result.toPreset(fileName)) to result
    }

    fun userPresets(): List<Preset> = presets.load()
    fun savePreset(preset: Preset): Preset = presets.save(preset)
    fun renamePreset(id: String, name: String) = presets.rename(id, name)
    fun duplicatePreset(id: String, name: String) = presets.duplicate(id, name)
    fun deletePreset(id: String) = presets.delete(id)

    private fun readLimited(uri: Uri, limit: Int): ByteArray =
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > limit) throw IOException("File too large")
            }
            out.toByteArray()
        } ?: throw IOException("Cannot open $uri")

    private fun <T> readList(file: File, serializer: KSerializer<T>): List<T> =
        runCatching { json.decodeFromString(ListSerializer(serializer), file.readText()) }.getOrDefault(emptyList())

    private fun <T> writeList(file: File, serializer: KSerializer<T>, list: List<T>) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(json.encodeToString(ListSerializer(serializer), list))
        tmp.renameTo(file)
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private companion object {
        const val MAX_LUT_BYTES = 16 * 1024 * 1024
        /** Photograin's pack is about 7 MB; a zip of LUTs from elsewhere can be larger. */
        const val MAX_PACK_BYTES = 64 * 1024 * 1024
        const val MAX_PACK_ENTRIES = 300
        const val MAX_PACK_UNPACKED = 512L * 1024 * 1024
        /** Presets with many masks run to a few hundred KB; anything far larger is not one. */
        const val MAX_PRESET_BYTES = 4 * 1024 * 1024
        val json = Json { ignoreUnknownKeys = true }
        /** Parsed LUTs shared by every screen; a 33³ table is about 430 KB. */
        val cache = ConcurrentHashMap<String, CubeLut>()
    }
}
