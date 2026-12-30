package io.github.dirak44.duplicatechecker.ui

import android.graphics.Bitmap
import android.text.format.Formatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.dirak44.duplicatechecker.R
import io.github.dirak44.duplicatechecker.data.Area
import io.github.dirak44.duplicatechecker.data.DuplicateGroup
import io.github.dirak44.duplicatechecker.data.Kind
import io.github.dirak44.duplicatechecker.data.MediaItem

@Composable
fun ResultsScreen(state: UiState, model: AppModel) {
    val result = state.result ?: return
    val context = LocalContext.current
    val chosen = remember(state.result, state.selected) { state.selectedItems }
    val bytes = Formatter.formatShortFileSize(context, chosen.sumOf { it.size })
    var confirm by remember { mutableStateOf(false) }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(pluralStringResource(R.plurals.confirm_title, chosen.size, chosen.size)) },
            text = {
                Text(
                    stringResource(R.string.confirm_frees, bytes) + " " + stringResource(
                        when (state.source) {
                            Source.PHONE_FILES -> R.string.confirm_phone_files
                            Source.NAS_FILES -> R.string.confirm_nas_files
                            else -> R.string.confirm_nas
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    model.deleteSelected()
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (result.groups.isEmpty()) {
                            stringResource(R.string.no_duplicates)
                        } else {
                            pluralStringResource(R.plurals.groups_found, result.groups.size, result.groups.size)
                        },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        listOfNotNull(
                            pluralStringResource(R.plurals.checked, result.total, result.total),
                            result.unchecked.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.unchecked, it, it) },
                            result.skippedFolders.takeIf { it > 0 }
                                ?.let { pluralStringResource(R.plurals.skipped_folders, it, it) },
                        ).joinToString(" "),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (result.groups.isNotEmpty()) {
                        Text(
                            stringResource(if (state.source.files) R.string.choose_files else R.string.choose_media),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row {
                            TextButton(onClick = model::selectAll) { Text(stringResource(R.string.select_all)) }
                            TextButton(onClick = model::selectNone) { Text(stringResource(R.string.select_none)) }
                        }
                    }
                }
            }
            if (state.source.files) {
                // Einzelne Zeilen statt einer Karte, damit auch Gruppen mit Tausenden Dateien flüssig bleiben.
                for (group in result.groups) {
                    item(key = group.hash) { GroupTitle(group, Modifier.padding(top = 12.dp)) }
                    items(group.items, key = { it.key }) { FileRow(it, it.key in state.selected, model) }
                }
            } else {
                items(result.groups, key = { it.items.first().area.name + it.hash }) { group ->
                    GroupCard(group, state.selected, model)
                }
            }
        }
        if (result.groups.isEmpty()) {
            Button(onClick = model::back, modifier = Modifier.fillMaxWidth().padding(20.dp)) { Text(stringResource(R.string.back)) }
        } else {
            Button(
                // Bei der Galerie fragt Android selbst nach, sonst muss die App das tun.
                onClick = { if (state.source == Source.PHONE) model.deleteSelected() else confirm = true },
                enabled = chosen.isNotEmpty() && !state.busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.fillMaxWidth().padding(20.dp),
            ) {
                Text(
                    when {
                        state.busy -> stringResource(R.string.deleting)
                        chosen.isEmpty() -> stringResource(R.string.nothing_selected)
                        else -> stringResource(R.string.delete_count, chosen.size, bytes)
                    },
                )
            }
        }
    }
}

@Composable
private fun GroupCard(group: DuplicateGroup, selected: Set<String>, model: AppModel) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            GroupTitle(group, Modifier.padding(horizontal = 16.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(group.items, key = { it.key }) { item ->
                    Tile(item, item.key in selected, model)
                }
            }
        }
    }
}

@Composable
private fun GroupTitle(group: DuplicateGroup, modifier: Modifier) {
    val first = group.items.first()
    val kind = when (first.kind) {
        Kind.PHOTO -> R.plurals.same_photos
        Kind.VIDEO -> R.plurals.same_videos
        Kind.FILE -> R.plurals.same_files
    }
    val area = when (first.area) {
        Area.NAS_PERSONAL -> R.string.area_personal
        Area.NAS_TEAM -> R.string.area_team
        else -> null
    }
    val size = Formatter.formatShortFileSize(LocalContext.current, first.size)
    Text(
        pluralStringResource(kind, group.items.size, group.items.size, size) +
            area?.let { " (${stringResource(it)})" }.orEmpty(),
        modifier,
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun FileRow(item: MediaItem, delete: Boolean, model: AppModel) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(colors.surfaceContainerHighest)
            .border(2.dp, if (delete) colors.error else colors.primary, shape)
            .toggleable(delete, role = Role.Checkbox) { model.toggleItem(item.key) }
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(item.name, style = MaterialTheme.typography.bodyLarge)
        // Der Ordner ist hier das Wichtigste und darf nicht abgeschnitten sein.
        Text(item.folder, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        Row {
            Text(
                item.dateText, Modifier.weight(1f),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
            Text(
                stringResource(if (delete) R.string.delete else R.string.keep),
                color = if (delete) colors.error else colors.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun Tile(item: MediaItem, delete: Boolean, model: AppModel) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    val bitmap by produceState<Bitmap?>(null, item.key) { value = model.thumbnail(item) }
    Column(
        Modifier.width(120.dp).toggleable(delete, role = Role.Checkbox) { model.toggleItem(item.key) },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier.size(120.dp).clip(shape).background(colors.primaryContainer)
                .border(3.dp, if (delete) colors.error else colors.primary, shape),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let {
                Image(
                    it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize().alpha(if (delete) 0.45f else 1f),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Text(
            stringResource(if (delete) R.string.delete else R.string.keep),
            color = if (delete) colors.error else colors.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(item.dateText, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
