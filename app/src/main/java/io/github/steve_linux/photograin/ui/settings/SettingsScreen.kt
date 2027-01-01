// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.Sync
import android.text.format.DateUtils
import io.github.steve_linux.photograin.data.ExportDestination
import io.github.steve_linux.photograin.data.FileNaming
import io.github.steve_linux.photograin.data.FaceIndexer
import io.github.steve_linux.photograin.data.FaceRecognizer
import io.github.steve_linux.photograin.data.FaceStore
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.data.SaveLocation
import io.github.steve_linux.photograin.data.RawDemosaic
import io.github.steve_linux.photograin.data.SettingsStore
import io.github.steve_linux.photograin.data.ThemeMode
import io.github.steve_linux.photograin.model.MaskQuality
import io.github.steve_linux.photograin.model.ModelPack
import io.github.steve_linux.photograin.ui.editor.ExportOptionsEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val SOURCE_URL = "https://github.com/steve-linux/photograin"
private const val LICENSE_URL = "https://www.gnu.org/licenses/gpl-3.0.html"

/** Open source code bundled in the app, with its license. */
private val LIBRARIES = listOf(
    "LibRaw" to "LGPL-2.1",
    "librtprocess (RawTherapee: RCD, AMaZE, highlight reconstruction)" to "GPL-3.0-or-later",
    "libjxl" to "BSD-3-Clause",
    "Highway" to "Apache-2.0 / BSD-3-Clause",
    "Brotli" to "MIT",
    "skcms" to "BSD-3-Clause",
    "libavif" to "BSD-2-Clause",
    "libaom" to "BSD-2-Clause + AOM Patent License 1.0",
    "ncnn" to "BSD-3-Clause",
    "glslang" to "BSD-3-Clause / BSD-2-Clause / MIT / Apache-2.0",
    "Real-ESRGAN (realesr-general-x4v3)" to "BSD-3-Clause",
    "U²-Net (u2netp)" to "Apache-2.0",
    "Sky segmentation U²-Net-p (xiongzhu666)" to "MIT",
    "MI-GAN (Picsart AI Research)" to "MIT",
    "MobileSAM (Segment Anything)" to "Apache-2.0",
    "IS-Net (DIS), model pack" to "Apache-2.0",
    "SAM 2.1 (Segment Anything 2), model packs" to "Apache-2.0",
    "SCUNet (AI noise reduction), model pack" to "Apache-2.0",
    "MediaPipe Selfie Multiclass and Face Landmarker (Google), AI masks pack" to "Apache-2.0",
    "DeepLab v3+ MobileNetV2 ADE20K (TensorFlow Model Garden), AI masks pack" to "Apache-2.0",
    "YuNet (Shiqi Yu, OpenCV Model Zoo), faces pack" to "MIT",
    "SFace (Yaoyao Zhong, OpenCV Model Zoo), faces pack" to "Apache-2.0",
    "AndroidX, Jetpack Compose, Material" to "Apache-2.0",
    "Kotlin, kotlinx.coroutines, kotlinx.serialization" to "Apache-2.0",
    "Source Sans 3" to "SIL Open Font License 1.1",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onClose: () -> Unit,
    onShowTips: () -> Unit,
    /** Opens at the AI models, as from the editor's notice about a missing pack. */
    atModels: Boolean = false,
) {
    val context = LocalContext.current
    val scroll = rememberScrollState()
    // Where the AI models start in the page, once laid out: scrolled to once when [atModels].
    var modelsTop by remember { mutableStateOf<Int?>(null) }
    var scrolledToModels by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(atModels, modelsTop) {
        val top = modelsTop
        if (atModels && top != null && !scrolledToModels) {
            scrolledToModels = true
            scroll.scrollTo(top)
        }
    }
    val store = remember { SettingsStore.get(context) }
    val settings by store.state.collectAsStateWithLifecycle()
    var showLibraries by rememberSaveable { mutableStateOf(false) }
    var tipsReset by rememberSaveable { mutableStateOf(false) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(tree, flags) }
            settings.folder?.takeIf { it != tree }?.let { old ->
                runCatching { context.contentResolver.releasePersistableUriPermission(old, flags) }
            }
            store.update { it.copy(saveLocation = SaveLocation.FOLDER, folder = tree) }
        }
    }

    BackHandler(onBack = onClose)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(bottom = 24.dp),
        ) {
            Section(R.string.settings_save)
            val picturesAvailable = Build.VERSION.SDK_INT >= 29
            Choice(
                title = stringResource(R.string.settings_save_pictures, ExportDestination.FOLDER_NAME),
                subtitle = stringResource(if (picturesAvailable) R.string.settings_save_pictures_jxl else R.string.settings_save_pictures_old),
                selected = settings.saveLocation == SaveLocation.PICTURES,
                enabled = picturesAvailable,
                onClick = { store.update { it.copy(saveLocation = SaveLocation.PICTURES) } },
            )
            Choice(
                title = stringResource(R.string.settings_save_folder),
                subtitle = settings.folder?.let(::folderLabel) ?: stringResource(R.string.settings_save_folder_none),
                selected = settings.saveLocation == SaveLocation.FOLDER,
                onClick = {
                    if (settings.folder == null) folderPicker.launch(null)
                    else store.update { it.copy(saveLocation = SaveLocation.FOLDER) }
                },
            )
            if (settings.saveLocation == SaveLocation.FOLDER) {
                TextButton(onClick = { folderPicker.launch(settings.folder) }, Modifier.padding(start = 56.dp)) {
                    Text(stringResource(R.string.settings_save_folder_change))
                }
            }
            Choice(
                title = stringResource(R.string.settings_save_ask),
                selected = settings.saveLocation == SaveLocation.ASK,
                onClick = { store.update { it.copy(saveLocation = SaveLocation.ASK) } },
            )

            Section(R.string.settings_naming)
            Choice(
                title = stringResource(R.string.settings_naming_original),
                subtitle = ExportDestination.fileName("IMG_1234.jpg", FileNaming.ORIGINAL, settings.export.format),
                selected = settings.naming == FileNaming.ORIGINAL,
                onClick = { store.update { it.copy(naming = FileNaming.ORIGINAL) } },
            )
            Choice(
                title = stringResource(R.string.settings_naming_date),
                subtitle = ExportDestination.fileName(null, FileNaming.DATE, settings.export.format),
                selected = settings.naming == FileNaming.DATE,
                onClick = { store.update { it.copy(naming = FileNaming.DATE) } },
            )

            Section(R.string.settings_export)
            Text(
                stringResource(R.string.settings_export_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(8.dp))
            ExportOptionsEditor(
                settings.export,
                onChange = { options -> store.update { it.copy(export = options) } },
                Modifier.padding(horizontal = 16.dp),
                allowUpscale = false,
                hdr = true,
            )

            Section(R.string.settings_appearance)
            for ((mode, label) in listOf(
                ThemeMode.SYSTEM to R.string.settings_theme_system,
                ThemeMode.LIGHT to R.string.settings_theme_light,
                ThemeMode.DARK to R.string.settings_theme_dark,
            )) {
                Choice(
                    title = stringResource(label),
                    selected = settings.theme == mode,
                    onClick = { store.update { it.copy(theme = mode) } },
                )
            }
            if (Build.VERSION.SDK_INT >= 33) {
                InfoRow(
                    title = stringResource(R.string.settings_language),
                    subtitle = stringResource(R.string.settings_language_hint),
                    onClick = {
                        open(context, Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                    },
                )
            }
            InfoRow(
                title = stringResource(R.string.settings_show_tips),
                subtitle = if (tipsReset) stringResource(R.string.settings_show_tips_done) else null,
                onClick = {
                    onShowTips()
                    tipsReset = true
                },
            )

            Column(Modifier.onGloballyPositioned { modelsTop = it.positionInParent().y.toInt() }) { ModelsSection() }

            MaskQualitySection(
                settings.subjectQuality,
                settings.selectionQuality,
                onSubject = { q -> store.update { it.copy(subjectQuality = q) } },
                onSelection = { q -> store.update { it.copy(selectionQuality = q) } },
            )

            RawSection(
                settings.rawDemosaic,
                settings.rawHighlights,
                onDemosaic = { d -> store.update { it.copy(rawDemosaic = d) } },
                onHighlights = { on -> store.update { it.copy(rawHighlights = on) } },
            )

            PeopleSection()

            SyncSection()

            Section(R.string.settings_about)
            InfoRow(title = stringResource(R.string.app_name), subtitle = stringResource(R.string.settings_version, versionName(context)))
            InfoRow(
                title = stringResource(R.string.settings_license),
                subtitle = stringResource(R.string.settings_license_value),
                onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(LICENSE_URL))) },
            )
            InfoRow(
                title = stringResource(R.string.settings_source),
                subtitle = SOURCE_URL.removePrefix("https://"),
                onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL))) },
            )
            InfoRow(title = stringResource(R.string.settings_libraries), onClick = { showLibraries = true })
        }
    }

    if (showLibraries) {
        AlertDialog(
            onDismissRequest = { showLibraries = false },
            title = { Text(stringResource(R.string.settings_libraries)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for ((name, license) in LIBRARIES) {
                        Text(name, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            license,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLibraries = false }) { Text(stringResource(android.R.string.ok)) }
            },
        )
    }
}

/** The model packs (see [ModelPack]): where to get them, and importing or removing each one. */
@Composable
private fun ModelsSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installed by ModelPacks.state.collectAsStateWithLifecycle()
    var importing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { ModelPacks.installed(context) } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        result = null
        scope.launch {
            result = withContext(Dispatchers.IO) {
                try {
                    ModelPacks.install(context, uri)
                    R.string.settings_model_imported
                } catch (_: ModelPacks.DamagedPack) {
                    R.string.settings_model_damaged
                } catch (_: ModelPacks.UnknownPack) {
                    R.string.settings_model_unknown
                } catch (_: Exception) {
                    R.string.settings_model_failed
                }
            }
            importing = false
        }
    }

    Section(R.string.settings_models)
    Text(
        stringResource(R.string.settings_models_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    InfoRow(
        title = stringResource(R.string.settings_models_download),
        subtitle = ModelPack.RELEASES_URL.removePrefix("https://"),
        onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(ModelPack.RELEASES_URL))) },
    )
    for (pack in ModelPack.all) {
        val isInstalled = installed?.contains(pack.id) == true
        val size = String.format(Locale.getDefault(), "%.0f MB", pack.bytes / 1e6)
        val (title, description) = when (pack) {
            ModelPack.DENOISE -> R.string.settings_model_denoise to R.string.settings_model_denoise_desc
            ModelPack.MASKS -> R.string.settings_model_masks to R.string.settings_model_masks_desc
            ModelPack.DEPTH -> R.string.settings_model_depth to R.string.settings_model_depth_desc
            ModelPack.FACES -> R.string.settings_model_faces to R.string.settings_model_faces_desc
            ModelPack.SEARCH -> R.string.settings_model_search to R.string.settings_model_search_desc
            ModelPack.SAM2_TINY -> R.string.settings_model_sam2_tiny to R.string.settings_model_sam2_tiny_desc
            ModelPack.SAM2_SMALL -> R.string.settings_model_sam2_small to R.string.settings_model_sam2_small_desc
            ModelPack.STYLES -> R.string.settings_model_styles to R.string.settings_model_styles_desc
            else -> R.string.settings_model_isnet to R.string.settings_model_isnet_desc
        }
        InfoRow(
            title = stringResource(title),
            subtitle = if (isInstalled) {
                stringResource(R.string.settings_model_installed)
            } else {
                stringResource(description, size)
            },
        )
        Row(Modifier.padding(horizontal = 16.dp)) {
            if (!isInstalled) {
                // Opened in the browser, which downloads the file: the app itself never goes online.
                OutlinedButton(onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(pack.downloadUrl))) }) {
                    Text(stringResource(R.string.settings_model_download))
                }
                Spacer(Modifier.width(8.dp))
            }
            OutlinedButton(enabled = !importing, onClick = { picker.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) {
                Text(stringResource(R.string.settings_model_import))
            }
            if (isInstalled) {
                Spacer(Modifier.width(8.dp))
                TextButton(enabled = !importing, onClick = {
                    scope.launch { withContext(Dispatchers.IO) { ModelPacks.remove(context, pack) } }
                }) {
                    Text(stringResource(R.string.settings_model_remove))
                }
            }
        }
    }
    if (importing) {
        Text(
            stringResource(R.string.settings_model_importing),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
    }
    result?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodySmall,
            color = if (it == R.string.settings_model_imported) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
        )
    }
}

/**
 * The quality of the subject mask and of the object selection (see [MaskQuality]): which model
 * each uses, and whether its pack is installed.
 */
@Composable
private fun MaskQualitySection(
    subject: MaskQuality,
    selection: MaskQuality,
    onSubject: (MaskQuality) -> Unit,
    onSelection: (MaskQuality) -> Unit,
) {
    val installed by ModelPacks.state.collectAsStateWithLifecycle()
    Section(R.string.settings_mask_quality)
    Text(
        stringResource(R.string.settings_mask_quality_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    // IS-Net is the largest subject model, so the subject has two qualities: medium, which
    // uses IS-Net too, shows as high.
    val subjectShown = if (subject == MaskQuality.MEDIUM) MaskQuality.HIGH else subject
    val groups = listOf(
        Triple(
            R.string.settings_quality_subject,
            subjectShown to onSubject,
            listOf(Triple(MaskQuality.LIGHT, "U²-Net-p", null), Triple(MaskQuality.HIGH, "IS-Net", ModelPack.ISNET)),
        ),
        Triple(
            R.string.settings_quality_selection,
            selection to onSelection,
            listOf(
                Triple(MaskQuality.LIGHT, "MobileSAM", null),
                Triple(MaskQuality.MEDIUM, "SAM 2.1 tiny", ModelPack.SAM2_TINY),
                Triple(MaskQuality.HIGH, "SAM 2.1 small", ModelPack.SAM2_SMALL),
            ),
        ),
    )
    for ((title, choice, models) in groups) {
        val (current, onChoose) = choice
        Text(
            stringResource(title),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
        )
        for ((quality, name, pack) in models) {
            val label = when (quality) {
                MaskQuality.LIGHT -> R.string.settings_quality_light
                MaskQuality.MEDIUM -> R.string.settings_quality_medium
                MaskQuality.HIGH -> R.string.settings_quality_high
            }
            val status = when {
                pack == null -> R.string.settings_quality_included
                installed?.contains(pack.id) == true -> R.string.settings_quality_installed
                else -> R.string.settings_quality_missing
            }
            Choice(
                title = stringResource(label),
                subtitle = stringResource(status, name),
                selected = current == quality,
                onClick = { onChoose(quality) },
            )
        }
    }
}

/**
 * How RAW files are developed at full resolution: the demosaicing algorithm and highlight
 * reconstruction (see raw_develop.h). Applies to photos opened afterwards.
 */
@Composable
private fun RawSection(
    demosaic: RawDemosaic,
    highlights: Boolean,
    onDemosaic: (RawDemosaic) -> Unit,
    onHighlights: (Boolean) -> Unit,
) {
    Section(R.string.settings_raw)
    Text(
        stringResource(R.string.settings_raw_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    val choices = listOf(
        Triple(RawDemosaic.RCD, R.string.settings_raw_rcd, R.string.settings_raw_rcd_desc),
        Triple(RawDemosaic.AMAZE, R.string.settings_raw_amaze, R.string.settings_raw_amaze_desc),
        Triple(RawDemosaic.AHD, R.string.settings_raw_ahd, R.string.settings_raw_ahd_desc),
    )
    for ((value, title, desc) in choices) {
        Choice(
            title = stringResource(title),
            subtitle = stringResource(desc),
            selected = demosaic == value,
            onClick = { onDemosaic(value) },
        )
    }
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = highlights, role = Role.Switch, onValueChange = onHighlights)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_raw_highlights), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.settings_raw_highlights_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = highlights, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
    }
}

/**
 * The People view (see [FaceStore]): off until turned on, its data on the phone only, and the
 * button that deletes all of it.
 */
@Composable
private fun PeopleSection() {
    val context = LocalContext.current
    val store = remember { FaceStore.get(context) }
    val enabled by store.enabled.collectAsStateWithLifecycle()
    var turningOff by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var deleted by remember { mutableStateOf(false) }

    Section(R.string.settings_people)
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = enabled, role = Role.Switch, onValueChange = { on ->
                if (on) {
                    store.setEnabled(true)
                    deleted = false
                } else {
                    turningOff = true
                }
            })
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.settings_people_enable), style = MaterialTheme.typography.bodyLarge)
            Text(
                stringResource(R.string.settings_people_enable_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = enabled, onCheckedChange = null, modifier = Modifier.padding(start = 16.dp))
    }
    Text(
        stringResource(R.string.people_privacy),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    OutlinedButton(onClick = { deleting = true }, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(stringResource(R.string.settings_people_delete))
    }
    if (deleted) {
        Text(
            stringResource(R.string.settings_people_deleted),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }

    fun delete() {
        store.clear()
        FaceRecognizer.free()
        deleted = true
    }
    if (turningOff) {
        AlertDialog(
            onDismissRequest = { turningOff = false },
            title = { Text(stringResource(R.string.settings_people_off_title)) },
            text = { Text(stringResource(R.string.settings_people_off_body)) },
            confirmButton = {
                TextButton(onClick = {
                    store.setEnabled(false)
                    delete()
                    turningOff = false
                }) { Text(stringResource(R.string.settings_people_off_delete)) }
            },
            dismissButton = {
                TextButton(onClick = {
                    store.setEnabled(false)
                    FaceIndexer.cancel()
                    FaceRecognizer.free()
                    turningOff = false
                }) { Text(stringResource(R.string.settings_people_off_keep)) }
            },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.settings_people_delete)) },
            text = { Text(stringResource(R.string.settings_people_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    delete()
                    deleting = false
                }) { Text(stringResource(R.string.settings_people_delete_confirm)) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.look_cancel)) } },
        )
    }
}

/**
 * Sync with a folder the person picks: a Syncthing folder, or one of a cloud app such as
 * Nextcloud that offers its files to Android. Photograin itself never goes online.
 */
@Composable
private fun SyncSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var folder by remember { mutableStateOf(Sync.folder(context)) }
    var last by remember { mutableStateOf(Sync.lastResult(context)) }
    val running by Sync.running.collectAsStateWithLifecycle()
    val sync = {
        scope.launch { last = withContext(Dispatchers.IO) { Sync.run(context) } }
        Unit
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree: Uri? ->
        if (tree != null) {
            Sync.setFolder(context, tree)
            folder = tree
            last = null
            sync()
        }
    }

    Section(R.string.settings_sync)
    Text(
        stringResource(R.string.settings_sync_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
    InfoRow(
        title = stringResource(R.string.settings_sync_folder),
        subtitle = folder?.let(::folderLabel) ?: stringResource(R.string.settings_sync_no_folder),
        onClick = { picker.launch(folder) },
    )
    if (folder != null) {
        Row(Modifier.padding(horizontal = 16.dp)) {
            OutlinedButton(enabled = !running, onClick = sync) { Text(stringResource(R.string.settings_sync_now)) }
            Spacer(Modifier.width(8.dp))
            TextButton(enabled = !running, onClick = {
                Sync.setFolder(context, null)
                folder = null
                last = null
            }) { Text(stringResource(R.string.settings_sync_stop)) }
        }
        if (running) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        last?.let { r ->
            val time = DateUtils.getRelativeTimeSpanString(r.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
            Text(
                if (r.error != null) stringResource(R.string.settings_sync_failed, time, r.error)
                else buildString {
                    append(stringResource(R.string.settings_sync_done, time, r.uploaded, r.downloaded, r.merged))
                    if (r.missing > 0) append(' ').append(stringResource(R.string.settings_sync_missing, r.missing))
                    if (r.unreadable > 0) append(' ').append(stringResource(R.string.settings_sync_unreadable, r.unreadable))
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (r.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
    }
}

@Composable
private fun Section(title: Int) {
    HorizontalDivider(Modifier.padding(top = 16.dp))
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun Choice(title: String, selected: Boolean, onClick: () -> Unit, subtitle: String? = null, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth()
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column(Modifier.padding(start = 16.dp)) {
            val color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            Text(title, style = MaterialTheme.typography.bodyLarge, color = color)
            subtitle?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun InfoRow(title: String, subtitle: String? = null, onClick: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        subtitle?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** "Pictures/Mine" from a tree such as primary:Pictures/Mine. */
private fun folderLabel(tree: Uri): String =
    runCatching { DocumentsContract.getTreeDocumentId(tree).substringAfter(':').ifBlank { "/" } }.getOrDefault(tree.toString())

private fun versionName(context: Context): String =
    runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    }
}
