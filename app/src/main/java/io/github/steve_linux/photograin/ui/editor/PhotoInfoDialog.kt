// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.steve_linux.photograin.R
import android.net.Uri
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.AssistChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.data.CatalogStore
import io.github.steve_linux.photograin.data.ContentEmbedder
import io.github.steve_linux.photograin.data.ContentIndexer
import io.github.steve_linux.photograin.ui.catalog.AlbumPickerDialog
import io.github.steve_linux.photograin.ui.catalog.KeywordsDialog
import io.github.steve_linux.photograin.ui.catalog.contentLabel
import io.github.steve_linux.photograin.data.LoadedImage
import io.github.steve_linux.photograin.data.Metadata
import io.github.steve_linux.photograin.data.MetadataEntry
import io.github.steve_linux.photograin.data.ModelPacks
import io.github.steve_linux.photograin.data.Preferences
import io.github.steve_linux.photograin.data.XmpSidecars
import io.github.steve_linux.photograin.model.ContentVocabulary
import io.github.steve_linux.photograin.model.PhotoLibraryQuery
import io.github.steve_linux.photograin.ui.home.ColorLabelPicker
import io.github.steve_linux.photograin.model.XmpSidecar
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The original's size and the EXIF data worth knowing, grouped as the export dialog groups them. */
@Composable
fun PhotoInfoDialog(image: LoadedImage, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { Preferences(context) }
    var rating by remember(image.uri, preferences) { mutableIntStateOf(preferences.rating(image.uri)) }
    var flag by remember(image.uri, preferences) { mutableStateOf(preferences.flag(image.uri)) }
    var label by remember(image.uri, preferences) { mutableStateOf(preferences.label(image.uri)) }
    val entries by produceState<List<MetadataEntry>?>(null, image.uri) {
        value = withContext(Dispatchers.IO) { Metadata.read(context, image.uri) }
    }
    var catalogDialog by remember { mutableIntStateOf(0) }
    when (catalogDialog) {
        1 -> KeywordsDialog(listOf(image.uri)) { catalogDialog = 0 }
        2 -> AlbumPickerDialog(listOf(image.uri)) { catalogDialog = 0 }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.photo_info)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                image.displayName?.let { InfoRow(stringResource(R.string.metadata_file), it) }
                InfoRow(stringResource(R.string.metadata_size), "${image.sourceWidth} × ${image.sourceHeight}")
                PhotoFlagPicker(flag) { chosen ->
                    preferences.setFlag(image.uri, chosen)
                    flag = chosen
                }
                PhotoRatingPicker(rating) { stars ->
                    preferences.setRating(image.uri, stars)
                    rating = stars
                }
                ColorLabelPicker(label) { chosen ->
                    preferences.setLabel(image.uri, chosen)
                    label = chosen
                }
                PhotoCatalogInfo(image.uri, onKeywords = { catalogDialog = 1 }, onAlbums = { catalogDialog = 2 })
                XmpSidecarActions(image, onRead = { sidecar ->
                    if (sidecar.rejected) {
                        preferences.setFlag(image.uri, PhotoLibraryQuery.Flag.REJECT)
                        flag = PhotoLibraryQuery.Flag.REJECT
                    }
                    if (sidecar.rating > 0) {
                        preferences.setRating(image.uri, sidecar.rating)
                        rating = sidecar.rating
                    }
                    if (sidecar.label != PhotoLibraryQuery.ColorLabel.NONE) {
                        preferences.setLabel(image.uri, sidecar.label)
                        label = sidecar.label
                    }
                })
                val list = entries ?: return@Column
                if (list.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        stringResource(R.string.metadata_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for ((group, items) in list.groupBy { it.group }) {
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(group.label), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    for (e in items) InfoRow(stringResource(e.label), e.value)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/** Pick or reject, as Lightroom flags photos; choosing the same flag again clears it. */
@Composable
private fun PhotoFlagPicker(flag: PhotoLibraryQuery.Flag, onFlag: (PhotoLibraryQuery.Flag) -> Unit) {
    Text(
        stringResource(R.string.photo_flag),
        modifier = Modifier.padding(top = 12.dp),
        style = MaterialTheme.typography.labelLarge,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(
            selected = flag == PhotoLibraryQuery.Flag.PICK,
            onClick = { onFlag(if (flag == PhotoLibraryQuery.Flag.PICK) PhotoLibraryQuery.Flag.NONE else PhotoLibraryQuery.Flag.PICK) },
            label = { Text(stringResource(R.string.photo_flag_pick)) },
            leadingIcon = { Icon(Icons.Outlined.Flag, contentDescription = null, Modifier.size(18.dp)) },
        )
        FilterChip(
            selected = flag == PhotoLibraryQuery.Flag.REJECT,
            onClick = { onFlag(if (flag == PhotoLibraryQuery.Flag.REJECT) PhotoLibraryQuery.Flag.NONE else PhotoLibraryQuery.Flag.REJECT) },
            label = { Text(stringResource(R.string.photo_flag_reject)) },
            leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null, Modifier.size(18.dp)) },
        )
    }
}

@Composable
private fun PhotoRatingPicker(rating: Int, onRating: (Int) -> Unit) {
    Text(
        stringResource(R.string.photo_rating),
        modifier = Modifier.padding(top = 12.dp),
        style = MaterialTheme.typography.labelLarge,
    )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val buttonWidth = minOf(48.dp, maxWidth / 5)
        Row(Modifier.selectableGroup()) {
            for (stars in 1..5) {
                Box(
                    Modifier.size(buttonWidth, 48.dp).selectable(
                        selected = rating == stars,
                        role = Role.RadioButton,
                        onClick = { onRating(stars) },
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (stars <= rating) Icons.Filled.Star else Icons.Outlined.StarBorder,
                        contentDescription = pluralStringResource(R.plurals.photo_rating_stars, stars, stars),
                        tint = if (stars <= rating) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    if (rating != 0) {
        TextButton(onClick = { onRating(0) }) { Text(stringResource(R.string.photo_rating_clear)) }
    }
}

/** The photo's keywords, its albums and what it shows, each with a way to change it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PhotoCatalogInfo(uri: Uri, onKeywords: () -> Unit, onAlbums: () -> Unit) {
    val context = LocalContext.current
    val catalog by CatalogStore.get(context).state.collectAsStateWithLifecycle()
    val key = CatalogStore.keyOf(uri)
    val keywords = catalog.keywords(key)
    val albums = catalog.albumsOf(uri.toString())
    val content = catalog.content(key)
    val analyzing by ContentIndexer.progress.collectAsStateWithLifecycle()
    // What the search pack found, by the names of its vocabulary, in the language of the app.
    val packs by ModelPacks.state.collectAsStateWithLifecycle()
    val vocabulary by produceState<ContentVocabulary?>(null, packs) {
        value = withContext(Dispatchers.IO) { ContentEmbedder.vocabulary(context) }
    }
    val italian = stringResource(R.string.content_words_language) == "it"
    val concepts = catalog.concepts(key)?.let { ids ->
        vocabulary?.let { v -> ids.mapNotNull { v.label(it, italian) }.distinct().take(MAX_CONCEPTS) }
    }

    CatalogHeading(R.string.keywords, R.string.keywords_edit, onKeywords)
    Text(
        keywords.joinToString(", ").ifEmpty { stringResource(R.string.keywords_none) },
        style = MaterialTheme.typography.bodyMedium,
        color = if (keywords.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
    CatalogHeading(R.string.albums, R.string.album_add, onAlbums)
    Text(
        albums.joinToString(", ") { it.name }.ifEmpty { stringResource(R.string.album_in_none) },
        style = MaterialTheme.typography.bodyMedium,
        color = if (albums.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
    )
    val canAnalyze = ContentIndexer.isAvailable(context)
    CatalogHeading(
        R.string.content, R.string.gallery_analyze,
        onClick = if (canAnalyze && analyzing == null) ({ ContentIndexer.analyze(context, listOf(uri), again = true) }) else null,
    )
    when {
        analyzing != null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
        concepts != null && concepts.isEmpty() -> Text(
            stringResource(R.string.content_nothing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        concepts != null -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (name in concepts) AssistChip(onClick = {}, label = { Text(name) })
        }
        content == null -> Text(
            stringResource(if (canAnalyze) R.string.content_not_analyzed else R.string.gallery_analyze_needs_pack),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content.isEmpty() -> Text(
            stringResource(R.string.content_nothing),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (tag in content) AssistChip(onClick = {}, label = { Text(stringResource(contentLabel(tag))) })
        }
    }
}

/**
 * Reads the rating, rejection and keywords of a photo from an .xmp sidecar, as Lightroom,
 * darktable or digiKam write them, or saves them to one. The person picks the file: Android
 * gives an app no access to the files beside a photo.
 */
@Composable
private fun XmpSidecarActions(image: LoadedImage, onRead: (XmpSidecar) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember(image.uri) { mutableStateOf<Int?>(null) }
    val reader = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val sidecar = withContext(Dispatchers.IO) { runCatching { XmpSidecars.read(context, uri) }.getOrNull() }
            if (sidecar == null) {
                status = R.string.xmp_sidecar_invalid
            } else {
                onRead(sidecar)
                if (sidecar.keywords.isNotEmpty()) withContext(Dispatchers.IO) {
                    CatalogStore.get(context).editKeywords(listOf(image.uri), sidecar.keywords, emptyList())
                }
                status = R.string.xmp_sidecar_read
            }
        }
    }
    val writer = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(XmpSidecars.MIME_TYPE)) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { XmpSidecars.write(context, image.uri, uri) }.isSuccess }
            status = if (ok) R.string.xmp_sidecar_saved else R.string.xmp_sidecar_failed
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.xmp_sidecar), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        TextButton(onClick = { reader.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.xmp_sidecar_open)) }
        TextButton(onClick = { writer.launch(XmpSidecars.fileName(image.displayName)) }) {
            Text(stringResource(R.string.xmp_sidecar_save))
        }
    }
    status?.let {
        Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CatalogHeading(title: Int, action: Int, onClick: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(title), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        if (onClick != null) TextButton(onClick = onClick) { Text(stringResource(action)) }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.4f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
    }
}

/** At most this many of the things the search pack found are shown, the clearest first. */
private const val MAX_CONCEPTS = 12
