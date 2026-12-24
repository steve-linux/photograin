// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.data

import android.content.Context
import android.net.Uri
import io.github.steve_linux.photograin.model.MaskQuality
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SaveLocation {
    /** Pictures/Photograin, through MediaStore: no permission needed on Android 10 and later. */
    PICTURES,

    /** A folder the user picked once, kept with a persistable permission. */
    FOLDER,

    /** The system "save as" dialog every time. */
    ASK,
}

enum class FileNaming { ORIGINAL, DATE }

enum class ThemeMode { SYSTEM, LIGHT, DARK }

/**
 * How RAW files are demosaiced, in the order the native code numbers them (raw_develop.h).
 * RCD and AMaZE come from librtprocess, RawTherapee's algorithms; AHD is LibRaw's.
 */
enum class RawDemosaic { AHD, RCD, AMAZE }

data class AppSettings(
    val saveLocation: SaveLocation = SaveLocation.PICTURES,
    val folder: Uri? = null,
    val naming: FileNaming = FileNaming.ORIGINAL,
    /** Starting values of the export dialog, including whether to keep metadata and location. */
    val export: ExportOptions = ExportOptions(),
    val theme: ThemeMode = ThemeMode.SYSTEM,
    /** The model of the subject mask (see SubjectSegmenter): the best installed by default. */
    val subjectQuality: MaskQuality = MaskQuality.HIGH,
    /** The model of the object selection with a tap (see ObjectSelector). */
    val selectionQuality: MaskQuality = MaskQuality.HIGH,
    /** Demosaicing of RAW files at full resolution (the quick preview at half size skips it). */
    val rawDemosaic: RawDemosaic = RawDemosaic.RCD,
    /** Rebuild clipped RAW highlights from the surrounding colors instead of blending them to white. */
    val rawHighlights: Boolean = true,
)

/** App-wide settings in SharedPreferences, shared by every screen through [state]. */
class SettingsStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppSettings> = _state.asStateFlow()

    val value: AppSettings get() = _state.value

    fun update(transform: (AppSettings) -> AppSettings) {
        val next = transform(_state.value)
        write(next)
        _state.value = next
    }

    private fun read(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            saveLocation = enumOf(prefs.getString(KEY_LOCATION, null), d.saveLocation),
            folder = prefs.getString(KEY_FOLDER, null)?.let(Uri::parse),
            naming = enumOf(prefs.getString(KEY_NAMING, null), d.naming),
            export = prefs.getString(KEY_EXPORT_JSON, null)?.let { text ->
                runCatching { ExportPresets.json.decodeFromString(ExportOptions.serializer(), text) }.getOrNull()
                    ?.let { it.copy(quality = it.quality.coerceIn(50, 100), upscale = 1, aiUpscale = false) }
            } ?: ExportOptions(
                format = enumOf(prefs.getString(KEY_FORMAT, null), d.export.format),
                quality = prefs.getInt(KEY_QUALITY, d.export.quality).coerceIn(50, 100),
                maxLongEdge = prefs.getInt(KEY_MAX_EDGE, 0).takeIf { it > 0 },
                keepLocation = prefs.getBoolean(KEY_LOCATION_TAGS, d.export.keepLocation),
                colorProfile = enumOf(prefs.getString(KEY_PROFILE, null), d.export.colorProfile),
                keepMetadata = prefs.getBoolean(KEY_METADATA, d.export.keepMetadata),
                dropped = prefs.getStringSet(KEY_DROPPED, null).orEmpty()
                    .mapNotNull { name -> MetadataGroup.entries.firstOrNull { it.name == name } }.toSet(),
            ),
            theme = enumOf(prefs.getString(KEY_THEME, null), d.theme),
            subjectQuality = enumOf(prefs.getString(KEY_SUBJECT_QUALITY, null), d.subjectQuality),
            selectionQuality = enumOf(prefs.getString(KEY_SELECTION_QUALITY, null), d.selectionQuality),
            rawDemosaic = enumOf(prefs.getString(KEY_RAW_DEMOSAIC, null), d.rawDemosaic),
            rawHighlights = prefs.getBoolean(KEY_RAW_HIGHLIGHTS, d.rawHighlights),
        )
    }

    private fun write(s: AppSettings) {
        prefs.edit()
            .putString(KEY_LOCATION, s.saveLocation.name)
            .putString(KEY_FOLDER, s.folder?.toString())
            .putString(KEY_NAMING, s.naming.name)
            .putString(KEY_FORMAT, s.export.format.name)
            .putInt(KEY_QUALITY, s.export.quality)
            .putInt(KEY_MAX_EDGE, s.export.maxLongEdge ?: 0)
            .putBoolean(KEY_LOCATION_TAGS, s.export.keepLocation)
            .putString(KEY_PROFILE, s.export.colorProfile.name)
            .putBoolean(KEY_METADATA, s.export.keepMetadata)
            .putStringSet(KEY_DROPPED, s.export.dropped.map { it.name }.toSet())
            // All of the export defaults, IPTC, sharpening and signature included; the keys above stay for older versions.
            .putString(KEY_EXPORT_JSON, ExportPresets.json.encodeToString(ExportOptions.serializer(), s.export))
            .putString(KEY_THEME, s.theme.name)
            .putString(KEY_SUBJECT_QUALITY, s.subjectQuality.name)
            .putString(KEY_SELECTION_QUALITY, s.selectionQuality.name)
            .putString(KEY_RAW_DEMOSAIC, s.rawDemosaic.name)
            .putBoolean(KEY_RAW_HIGHLIGHTS, s.rawHighlights)
            .apply()
    }

    companion object {
        private const val KEY_LOCATION = "save_location"
        private const val KEY_FOLDER = "save_folder"
        private const val KEY_NAMING = "file_naming"
        private const val KEY_FORMAT = "export_format"
        private const val KEY_QUALITY = "export_quality"
        private const val KEY_MAX_EDGE = "export_max_edge"
        private const val KEY_LOCATION_TAGS = "export_keep_location"
        private const val KEY_PROFILE = "export_color_profile"
        private const val KEY_METADATA = "export_keep_metadata"
        private const val KEY_DROPPED = "export_dropped_metadata"
        private const val KEY_THEME = "theme"
        private const val KEY_EXPORT_JSON = "export_options"
        private const val KEY_SUBJECT_QUALITY = "subject_quality"
        private const val KEY_SELECTION_QUALITY = "selection_quality"
        private const val KEY_RAW_DEMOSAIC = "raw_demosaic"
        private const val KEY_RAW_HIGHLIGHTS = "raw_highlights"

        @Volatile private var instance: SettingsStore? = null

        fun get(context: Context): SettingsStore = instance ?: synchronized(this) {
            instance ?: SettingsStore(context.applicationContext).also { instance = it }
        }

        private inline fun <reified E : Enum<E>> enumOf(name: String?, default: E): E =
            enumValues<E>().firstOrNull { it.name == name } ?: default
    }
}
