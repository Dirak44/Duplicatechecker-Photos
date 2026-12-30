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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.dirak44.duplicatechecker.data.DuplicateGroup
import io.github.dirak44.duplicatechecker.data.MediaItem

@Composable
fun ResultsScreen(state: UiState, model: MainViewModel) {
    val result = state.result ?: return
    val context = LocalContext.current
    val chosen = remember(state.result, state.selected) { state.selectedItems }
    val bytes = Formatter.formatShortFileSize(context, chosen.sumOf { it.size })
    var confirm by remember { mutableStateOf(false) }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (chosen.size == 1) "1 Datei vom NAS löschen?" else "${chosen.size} Dateien vom NAS löschen?") },
            text = {
                Text(
                    "Das gibt $bytes frei. Wiederherstellen kannst du sie nur, wenn auf dem NAS der Papierkorb für " +
                        "den Foto-Ordner eingeschaltet ist. Sonst sind sie endgültig weg.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    model.deleteSelected()
                }) { Text("Löschen", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Abbrechen") } },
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
                        when (result.groups.size) {
                            0 -> "Keine Duplikate"
                            1 -> "1 Gruppe mit Duplikaten"
                            else -> "${result.groups.size} Gruppen mit Duplikaten"
                        },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        "${result.total} Dateien geprüft." +
                            if (result.unchecked > 0) " ${result.unchecked} liessen sich nicht vergleichen." else "",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (result.groups.isNotEmpty()) {
                        Text(
                            "Tippe auf ein Bild, um zu wählen, was bleibt.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row {
                            TextButton(onClick = model::selectAll) { Text("Alle Duplikate wählen") }
                            TextButton(onClick = model::selectNone) { Text("Keine") }
                        }
                    }
                }
            }
            items(result.groups, key = { it.items.first().area + it.hash }) { group ->
                GroupCard(group, state.selected, model)
            }
        }
        if (result.groups.isEmpty()) {
            Button(onClick = model::back, modifier = Modifier.fillMaxWidth().padding(20.dp)) { Text("Zurück") }
        } else {
            Button(
                // Auf dem Handy fragt Android selbst nach, auf dem NAS muss die App das tun.
                onClick = { if (state.source == Source.NAS) confirm = true else model.deleteSelected() },
                enabled = chosen.isNotEmpty() && !state.busy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.fillMaxWidth().padding(20.dp),
            ) {
                Text(
                    when {
                        state.busy -> "Wird gelöscht …"
                        chosen.isEmpty() -> "Nichts ausgewählt"
                        else -> "${chosen.size} löschen ($bytes)"
                    },
                )
            }
        }
    }
}

@Composable
private fun GroupCard(group: DuplicateGroup, selected: Set<String>, model: MainViewModel) {
    val context = LocalContext.current
    val first = group.items.first()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "${group.items.size} gleiche ${if (first.isVideo) "Videos" else "Fotos"}, je " +
                    "${Formatter.formatShortFileSize(context, first.size)} (${first.area})",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.titleSmall,
            )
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
private fun Tile(item: MediaItem, delete: Boolean, model: MainViewModel) {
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
            if (delete) "Löschen" else "Behalten",
            color = if (delete) colors.error else colors.primary,
            style = MaterialTheme.typography.labelLarge,
        )
        Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(item.dateText, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
