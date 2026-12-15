// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import io.github.steve_linux.photograin.model.ColorProfile
import io.github.steve_linux.photograin.model.OutputSharpening
import io.github.steve_linux.photograin.model.SharpenAmount
import io.github.steve_linux.photograin.model.SharpenTarget
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** A named set of export options, such as "Web 2048 + signature". */
@Serializable
data class ExportPreset(
    val id: String,
    val name: String,
    val options: ExportOptions,
    /** Set on the presets that come with the app; their names are translated, see [BuiltInExport]. */
    val builtIn: BuiltInExport? = null,
) {
    /**
     * [current] with this preset applied. A built-in preset sets only the technical choices
     * (format, size, color, sharpening, file name) and keeps the author, IPTC and signature
     * already filled in. A saved one sets everything, but keeps the photo's own title and caption
     * when it has none.
     */
    fun applyTo(current: ExportOptions): ExportOptions = if (builtIn != null) {
        current.copy(
            format = options.format,
            quality = options.quality,
            maxLongEdge = options.maxLongEdge,
            upscale = 1,
            aiUpscale = false,
            colorProfile = options.colorProfile,
            sharpening = options.sharpening,
            nameTemplate = options.nameTemplate,
        )
    } else {
        options.copy(
            iptc = options.iptc.copy(
                title = options.iptc.title.ifBlank { current.iptc.title },
                caption = options.iptc.caption.ifBlank { current.iptc.caption },
            ),
        )
    }

    /** Whether [current] is what applying this preset to it gives. */
    fun matches(current: ExportOptions): Boolean = applyTo(current) == current
}

@Serializable
enum class BuiltInExport { WEB, SOCIAL, PRINT }

object ExportPresets {
    val BUILT_IN: List<ExportPreset> = listOf(
        ExportPreset(
            "builtin-web", "Web 2048",
            ExportOptions(
                format = ExportFormat.JPEG, quality = 85, maxLongEdge = 2048,
                sharpening = OutputSharpening(SharpenTarget.SCREEN, SharpenAmount.STANDARD),
                nameTemplate = "{name}_web",
            ),
            BuiltInExport.WEB,
        ),
        ExportPreset(
            "builtin-social", "Social 1080",
            ExportOptions(
                format = ExportFormat.JPEG, quality = 90, maxLongEdge = 1080,
                sharpening = OutputSharpening(SharpenTarget.SCREEN, SharpenAmount.HIGH),
                nameTemplate = "{name}_social",
            ),
            BuiltInExport.SOCIAL,
        ),
        ExportPreset(
            "builtin-print", "Print",
            ExportOptions(
                format = ExportFormat.TIFF, maxLongEdge = null, colorProfile = ColorProfile.ADOBE_RGB,
                sharpening = OutputSharpening(SharpenTarget.GLOSSY, SharpenAmount.STANDARD),
                nameTemplate = "{name}_print",
            ),
            BuiltInExport.PRINT,
        ),
    )

    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encode(presets: List<ExportPreset>): String = json.encodeToString(ListSerializer(ExportPreset.serializer()), presets)

    /** Presets saved as [text]; an unreadable list reads as empty rather than failing the export. */
    fun decode(text: String?): List<ExportPreset> = if (text.isNullOrBlank()) {
        emptyList()
    } else {
        runCatching { json.decodeFromString(ListSerializer(ExportPreset.serializer()), text) }.getOrDefault(emptyList())
    }

    fun cleanName(name: String): String = name.trim().replace(Regex("\\s+"), " ").take(40)
}

/** The user's export presets, in SharedPreferences, shared by every screen through [state]. */
class ExportPresetStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("export_presets", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(ExportPresets.decode(prefs.getString(KEY, null)))
    val state: StateFlow<List<ExportPreset>> = _state.asStateFlow()

    /** Saves [options] as [name]; a preset of that name is replaced, so saving again updates it. */
    fun save(name: String, options: ExportOptions): ExportPreset? {
        val clean = ExportPresets.cleanName(name).takeIf { it.isNotEmpty() } ?: return null
        synchronized(this) {
            val existing = _state.value.firstOrNull { it.name.equals(clean, ignoreCase = true) }
            val preset = ExportPreset(existing?.id ?: UUID.randomUUID().toString(), clean, options)
            val next = if (existing != null) {
                _state.value.map { if (it.id == existing.id) preset else it }
            } else {
                _state.value + preset
            }
            write(next)
            return preset
        }
    }

    fun delete(id: String) = synchronized(this) {
        write(_state.value.filter { it.id != id })
    }

    private fun write(presets: List<ExportPreset>) {
        prefs.edit().putString(KEY, ExportPresets.encode(presets)).apply()
        _state.value = presets
    }

    companion object {
        private const val KEY = "presets"

        @Volatile private var instance: ExportPresetStore? = null

        fun get(context: Context): ExportPresetStore = instance ?: synchronized(this) {
            instance ?: ExportPresetStore(context.applicationContext).also { instance = it }
        }
    }
}
