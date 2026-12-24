package com.thejohnd0e.eaglet.edit

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.gallery.Entry
import com.thejohnd0e.eaglet.gallery.GalleryViewModel
import com.thejohnd0e.eaglet.gallery.count
import com.thejohnd0e.eaglet.gallery.filesText
import com.thejohnd0e.eaglet.gallery.flatten
import com.thejohnd0e.eaglet.library.fold

/** A folder and the names of those it is in. */
private class Place(val folder: Folder, val path: String)

private fun places(tree: List<Folder>, path: String = ""): List<Place> =
    tree.flatMap { listOf(Place(it, path)) + places(it.children, if (path.isEmpty()) it.name else "$path / ${it.name}") }

/**
 * Where to put the files. One tap is enough: the folders used last come first. Locked folders are not in the tree at
 * all, as in the sidebar.
 */
@Composable
internal fun FolderPicker(gallery: GalleryViewModel, files: Int, isMove: Boolean, onChoose: (Folder) -> Unit, onClose: () -> Unit) {
    val ui by gallery.ui.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(gallery.expanded.value) }
    val search = rememberTextFieldState()
    val places = remember(ui.tree) { places(ui.tree) }
    // The order is settled when the list opens.
    val recent = remember(places) { ui.recentFolders.mapNotNull { id -> places.firstOrNull { it.folder.id == id } } }
    val text = fold(search.text.toString().trim())
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth().fillMaxHeight(0.9f).imePadding(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(top = 20.dp, bottom = 8.dp)) {
                Text(
                    stringResource(if (isMove) R.string.folder_move else R.string.folder_add),
                    Modifier.padding(horizontal = 24.dp).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    stringResource(filesText(files), files),
                    Modifier.padding(horizontal = 24.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    state = search,
                    placeholder = { Text(stringResource(R.string.picker_search)) },
                    lineLimits = TextFieldLineLimits.SingleLine,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                )
                LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(horizontal = 8.dp)) {
                    if (text.isNotEmpty()) {
                        val found = places.filter { text in fold(it.folder.name) }
                        items(found, key = { it.folder.id }) { Choice(it, onChoose) }
                        if (found.isEmpty()) item { Label(R.string.picker_none) }
                    } else {
                        if (recent.isNotEmpty()) {
                            item { Label(R.string.picker_recent) }
                            items(recent, key = { "recent " + it.folder.id }) { Choice(it, onChoose) }
                            item { Label(R.string.picker_all) }
                        }
                        items(flatten(ui.tree, expanded), key = { it.folder.id }) { row ->
                            val folder = row.folder
                            val isExpanded = folder.id in expanded
                            val isParent = folder.children.isNotEmpty()
                            Entry(
                                folder.name, R.drawable.ic_folder,
                                count(ui, (if (isParent && !isExpanded) ui.counts else ui.ownCounts)[folder.id] ?: 0),
                                row.depth, isSelected = folder.id == ui.selection.folderId,
                                isFolder = true,
                                isExpanded = if (isParent) isExpanded else null,
                                onToggle = { expanded = if (isExpanded) expanded - folder.id else expanded + folder.id },
                            ) { onChoose(folder) }
                        }
                        if (ui.tree.isEmpty()) item { Label(R.string.folder_none) }
                    }
                }
                TextButton(onClose, Modifier.align(Alignment.End).padding(horizontal = 16.dp).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
    }
}

@Composable
private fun Choice(place: Place, onChoose: (Folder) -> Unit) =
    Entry(place.folder.name, R.drawable.ic_folder, place.path, 0, isSelected = false) { onChoose(place.folder) }

@Composable
private fun Label(text: Int) = Text(
    stringResource(text),
    Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    style = MaterialTheme.typography.labelLarge,
)
