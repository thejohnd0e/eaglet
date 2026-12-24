package com.thejohnd0e.eaglet.gallery

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thejohnd0e.eaglet.R
import com.thejohnd0e.eaglet.eagle.Folder
import com.thejohnd0e.eaglet.library.CatalogPhase
import com.thejohnd0e.eaglet.library.Unsorted
import java.util.Locale

internal class FolderRow(val folder: Folder, val depth: Int)

/**
 * Eagle's sidebar: the library, the sections and the folder tree without locked branches. A tap on a folder shows its
 * files; a folder with subfolders also expands, and a second tap collapses it. [onDone]: the choice is made and a
 * sidebar over the screen may go; after a folder with subfolders it is left open.
 */
@Composable
internal fun Sidebar(
    vm: GalleryViewModel,
    ui: GalleryState,
    isTrash: Boolean,
    /** `null` when there is no trash. */
    onTrash: (() -> Unit)?,
    onLibraries: () -> Unit,
    onFiles: () -> Unit,
    onHide: () -> Unit,
    onDone: () -> Unit,
) {
    val expanded by vm.expanded.collectAsStateWithLifecycle()
    val rows = remember(ui.tree, expanded) { flatten(ui.tree, expanded) }
    val total = remember(ui.tree) { countFolders(ui.tree) }
    val selection = ui.selection
    fun open(change: () -> Unit) {
        change()
        onFiles()
        onDone()
    }
    Column(Modifier.fillMaxSize()) {
        // Not in the list: the button and the library's name stay however far it is scrolled.
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onHide) { Icon(painterResource(R.drawable.ic_sidebar), stringResource(R.string.sidebar_hide)) }
            Row(
                Modifier.weight(1f)
                    .clickable(onClickLabel = stringResource(R.string.libraries_change), role = Role.Button) {
                        onDone()
                        onLibraries()
                    }
                    .heightIn(min = 48.dp).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(ui.libraryName, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(painterResource(R.drawable.ic_expand), null, Modifier.padding(start = 4.dp).size(18.dp))
            }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f), vm.folders, contentPadding = PaddingValues(bottom = 4.dp)) {
            item {
                val isAll = !isTrash && selection.folderId == null && selection.unsorted == null
                Entry(stringResource(R.string.all_files), R.drawable.ic_grid, count(ui, ui.all.size), 0, isAll) { open { vm.selectFolder(null) } }
            }
            items(Unsorted.entries, key = { it.name }) { section ->
                val icon = if (section == Unsorted.NO_FOLDER) R.drawable.ic_no_folder else R.drawable.ic_no_tags
                Entry(stringResource(unsortedTitle(section)), icon, count(ui, ui.unsortedCounts[section] ?: 0), 0, !isTrash && selection.unsorted == section) {
                    open { vm.selectUnsorted(section) }
                }
            }
            if (onTrash != null) {
                item {
                    Entry(stringResource(R.string.bin_title), R.drawable.ic_trash, "", 0, isTrash) {
                        onTrash()
                        onDone()
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.sidebar_folders, total),
                    Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp).semantics { heading() },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            items(rows, key = { it.folder.id }) { row ->
                val folder = row.folder
                val isExpanded = folder.id in expanded
                val isSelected = !isTrash && selection.folderId == folder.id
                val isParent = folder.children.isNotEmpty()
                // As in Eagle: a collapsed folder counts its subfolders too, an expanded one only its own items.
                val counts = if (ui.view.subfolders || isParent && !isExpanded) ui.counts else ui.ownCounts
                Entry(
                    folder.name, R.drawable.ic_folder, count(ui, counts[folder.id] ?: 0), row.depth, isSelected,
                    isFolder = true,
                    isExpanded = if (isParent) isExpanded else null,
                    onToggle = { vm.toggleFolder(folder.id) },
                ) {
                    if (!isParent) {
                        open { vm.selectFolder(folder.id) }
                    } else {
                        if (!isExpanded || isSelected) vm.toggleFolder(folder.id)
                        vm.selectFolder(folder.id)
                        onFiles()
                    }
                }
            }
            if (ui.tree.isEmpty() && ui.phase != CatalogPhase.LOADING) {
                item {
                    Text(stringResource(R.string.folder_none), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun countFolders(tree: List<Folder>): Int = tree.sumOf { 1 + countFolders(it.children) }

@StringRes
internal fun unsortedTitle(section: Unsorted) = when (section) {
    Unsorted.NO_FOLDER -> R.string.section_no_folder
    Unsorted.NO_TAGS -> R.string.section_no_tags
}

/** Until loading ends the number would be wrong. As in Eagle, a zero is not shown. */
internal fun count(ui: GalleryState, value: Int) = if (ui.phase == CatalogPhase.LOADING) "…" else if (value == 0) "" else "%,d".format(Locale.US, value)

@Composable
internal fun Entry(
    name: String,
    icon: Int,
    count: String,
    depth: Int,
    isSelected: Boolean,
    isFolder: Boolean = false,
    /** `null` when there is nothing to expand. */
    isExpanded: Boolean? = null,
    onToggle: () -> Unit = {},
    onClick: () -> Unit,
) = Row(
    Modifier.fillMaxWidth().padding(horizontal = 8.dp)
        .background(if (isSelected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, RoundedCornerShape(8.dp))
        .clickable(role = Role.Button, onClick = onClick)
        .semantics { selected = isSelected }
        .heightIn(min = 48.dp).padding(start = 16.dp * depth.coerceAtMost(6)),
    verticalAlignment = Alignment.CenterVertically,
) {
    // The arrow is on the left, as in Eagle. It only expands; the section does not change.
    if (isExpanded == null) {
        Spacer(Modifier.width(if (isFolder) 36.dp else 8.dp))
    } else {
        IconButton(onToggle, Modifier.width(36.dp)) {
            Icon(
                painterResource(R.drawable.ic_expand),
                stringResource(if (isExpanded) R.string.folder_collapse else R.string.folder_expand, name),
                Modifier.size(18.dp).rotate(if (isExpanded) 0f else -90f),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    Icon(painterResource(icon), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(name, Modifier.weight(1f).padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    Text(
        count,
        Modifier.padding(horizontal = 8.dp).widthIn(max = 160.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

internal fun flatten(tree: List<Folder>, expanded: Set<String>, depth: Int = 0): List<FolderRow> =
    tree.flatMap { listOf(FolderRow(it, depth)) + if (it.id in expanded) flatten(it.children, expanded, depth + 1) else emptyList() }
