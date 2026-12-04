// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.steve_linux.photograin.ui.catalog

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.steve_linux.photograin.R
import io.github.steve_linux.photograin.data.CatalogStore
import io.github.steve_linux.photograin.model.Catalog
import io.github.steve_linux.photograin.model.ContentTag

/** The name of what [tag] finds in a photo, as the person reads and searches it. */
@StringRes
fun contentLabel(tag: ContentTag): Int = when (tag) {
    ContentTag.PEOPLE -> R.string.content_people
    ContentTag.SKY -> R.string.content_sky
    ContentTag.SUNSET -> R.string.content_sunset
    ContentTag.WATER -> R.string.content_water
    ContentTag.SEA -> R.string.content_sea
    ContentTag.BEACH -> R.string.content_beach
    ContentTag.VEGETATION -> R.string.content_vegetation
    ContentTag.FLOWERS -> R.string.content_flowers
    ContentTag.MOUNTAINS -> R.string.content_mountains
    ContentTag.BUILDINGS -> R.string.content_buildings
    ContentTag.STREET -> R.string.content_street
    ContentTag.VEHICLES -> R.string.content_vehicles
    ContentTag.BOATS -> R.string.content_boats
    ContentTag.ANIMALS -> R.string.content_animals
    ContentTag.FOOD -> R.string.content_food
    ContentTag.INDOOR -> R.string.content_indoor
    ContentTag.LOW_LIGHT -> R.string.content_low_light
}

/** For each tag, the words a search finds it by: its name here and its English name. */
@Composable
fun rememberContentTerms(): (ContentTag) -> String {
    val names = ContentTag.entries.associateWith { stringResource(contentLabel(it)) }
    return remember(names) { { tag -> names.getValue(tag) + " " + tag.name.lowercase().replace('_', ' ') } }
}

/** Puts [uris] in albums or takes them out, and makes new albums; each tap is saved at once. */
@Composable
fun AlbumPickerDialog(uris: List<Uri>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember { CatalogStore.get(context) }
    val catalog by store.state.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("") }
    val photos = uris.map(Uri::toString)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.album_add_title, uris.size, uris.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (catalog.albums.isEmpty()) {
                    Text(
                        stringResource(R.string.album_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                for (album in catalog.albums) {
                    val inside = photos.count { it in album.photos }
                    val state = when (inside) {
                        0 -> ToggleableState.Off
                        photos.size -> ToggleableState.On
                        else -> ToggleableState.Indeterminate
                    }
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = state == ToggleableState.On,
                            role = Role.Checkbox,
                            onValueChange = { on -> if (on) store.addToAlbum(album.id, uris) else store.removeFromAlbum(album.id, uris) },
                        ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TriStateCheckbox(state = state, onClick = null)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(album.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                pluralStringResource(R.plurals.album_count, album.photos.size, album.photos.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                val create = {
                    if (name.isNotBlank()) {
                        store.createAlbum(name, uris)
                        name = ""
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.album_new)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { create() }),
                    trailingIcon = {
                        IconButton(onClick = create, enabled = name.isNotBlank()) {
                            Icon(Icons.Outlined.Add, stringResource(R.string.album_create))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/**
 * The keywords of [uris]: for one photo, its own; for several, those they all share, which can
 * be removed from all of them, while a keyword added goes to all of them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeywordsDialog(uris: List<Uri>, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val store = remember { CatalogStore.get(context) }
    val catalog by store.state.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf("") }
    val shared = uris.map { catalog.keywords(CatalogStore.keyOf(it)) }
        .reduceOrNull { a, b -> a.filter { k -> b.any { Catalog.normalize(it) == Catalog.normalize(k) } } }.orEmpty()
    val sharedNorm = shared.map(Catalog::normalize).toSet()
    val suggestions = catalog.allKeywords().filter { Catalog.normalize(it) !in sharedNorm }
        .filter { text.isBlank() || Catalog.normalize(it).startsWith(Catalog.normalize(text.trim())) }.take(12)
    val add = { words: List<String> ->
        store.editKeywords(uris, words, emptyList())
        text = ""
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pluralStringResource(R.plurals.keywords_title, uris.size, uris.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (shared.isEmpty()) {
                    Text(
                        stringResource(if (uris.size > 1) R.string.keywords_none_shared else R.string.keywords_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (keyword in shared) {
                        InputChip(
                            selected = true,
                            onClick = { store.editKeywords(uris, emptyList(), listOf(keyword)) },
                            label = { Text(keyword) },
                            trailingIcon = {
                                Icon(Icons.Outlined.Close, stringResource(R.string.keywords_remove, keyword), Modifier.size(18.dp))
                            },
                        )
                    }
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.keywords_add)) },
                    supportingText = { Text(stringResource(R.string.keywords_hint)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (text.isNotBlank()) add(listOf(text)) }),
                    trailingIcon = {
                        IconButton(onClick = { add(listOf(text)) }, enabled = text.isNotBlank()) {
                            Icon(Icons.Outlined.Add, stringResource(R.string.keywords_add))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                if (suggestions.isNotEmpty()) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (keyword in suggestions) {
                            SuggestionChip(onClick = { add(listOf(keyword)) }, label = { Text(keyword) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}
