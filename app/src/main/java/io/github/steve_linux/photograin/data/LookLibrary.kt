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

/** An imported LUT: [id] is the SHA-256 of its file, so importing the same file twice is a no-op. */
@Serializable
data class LutEntry(val id: String, val name: String)

/**
 * Imported .cube LUTs and the user's presets, kept in app storage. LUTs are copied in, so they
 * keep working after the original file is moved or deleted.
 */
class LookLibrary(private val context: Context) {
    private val lutDir = File(context.filesDir, "luts").apply { mkdirs() }
    private val lutIndex = File(lutDir, "index.json")
    private val presets = PresetStore(File(context.filesDir, "presets.json"))

    fun luts(): List<LutEntry> = readList(lutIndex, LutEntry.serializer())

    /**
     * Copies and validates the .cube file at [uri]; throws [IOException] with a reason if it is
     * not usable. A DNG camera profile (.dcp) is baked into a .cube table first (see DcpProfile).
     */
    fun importLut(uri: Uri): LutEntry {
        var dcp: ByteArray? = null
        val bytes = readLimited(uri, MAX_LUT_BYTES).let { raw ->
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
        luts().firstOrNull { it.id == id }?.let { return it }
        File(lutDir, "$id.cube").writeBytes(bytes)
        val name = lut.title ?: ImageLoader.queryName(context, uri)?.substringBeforeLast('.') ?: "LUT"
        val entry = LutEntry(id, name)
        writeList(lutIndex, LutEntry.serializer(), luts() + entry)
        cache[id] = lut.withCamera(dcp?.let(::cameraOf))
        return entry
    }

    /** The parsed LUT, or null if it is missing (deleted, or a recipe from another device). */
    fun loadLut(id: String): CubeLut? = cache[id] ?: runCatching {
        val dcp = File(lutDir, "$id.dcp").takeIf { it.isFile }?.readBytes()
        CubeLut.parse(File(lutDir, "$id.cube").readText()).withCamera(dcp?.let(::cameraOf))
    }.getOrNull()?.also { cache[id] = it }

    private fun cameraOf(dcp: ByteArray): DcpCamera? = runCatching { DcpProfile.parse(dcp).camera }.getOrNull()

    /** The imported table [profile] uses, or null for a built-in profile or a missing table. */
    fun profileLut(profile: Profile): CubeLut? = profile.lutId?.let(::loadLut)

    fun deleteLut(id: String) {
        writeList(lutIndex, LutEntry.serializer(), luts().filter { it.id != id })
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
        /** Presets with many masks run to a few hundred KB; anything far larger is not one. */
        const val MAX_PRESET_BYTES = 4 * 1024 * 1024
        val json = Json { ignoreUnknownKeys = true }
        /** Parsed LUTs shared by every screen; a 33³ table is about 430 KB. */
        val cache = ConcurrentHashMap<String, CubeLut>()
    }
}
